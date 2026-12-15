package cn.aftercare.ticket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aftercare.evidence.mcp.enabled", havingValue = "true")
class OrderEvidenceMcp {
    @Bean
    HttpServletStatelessServerTransport orderMcpTransport(ObjectMapper mapper) {
        return HttpServletStatelessServerTransport.builder().messageEndpoint("/mcp")
                .jsonMapper(new JacksonMcpJsonMapper(mapper)).build();
    }

    @Bean(destroyMethod = "close")
    McpStatelessSyncServer orderMcpServer(HttpServletStatelessServerTransport transport, OrderEvidenceService service,
                                         ObjectMapper mapper, @Value("${aftercare.evidence.mcp.ticket-id}") UUID scopedTicket) {
        if (scopedTicket == null) throw new IllegalArgumentException("Configure the ticket UUID granted to the MCP tool.");
        var schema = new McpSchema.JsonSchema("object", Map.of(
                "ticketId", Map.of("type", "string", "format", "uuid"),
                "revision", Map.of("type", "integer", "minimum", 1)),
                List.of("ticketId", "revision"), false, null, null);
        var tool = McpSchema.Tool.builder().name("lookup_order").inputSchema(schema)
                .description("Look up the saved order identifiers of the authorized ticket and record evidence.").build();
        return McpServer.sync(transport).serverInfo("aftercare-order-evidence", "0.1.0")
                .toolCall(tool, (context, request) -> {
                    UUID ticketId;
                    long revision;
                    try {
                        var arguments = request.arguments();
                        ticketId = UUID.fromString((String) arguments.get("ticketId"));
                        revision = new java.math.BigDecimal(arguments.get("revision").toString()).longValueExact();
                        if (revision < 1) return result("Invalid ticket version.", true);
                    } catch (RuntimeException ex) {
                        return result("Invalid ticket ID or version.", true);
                    }
                    if (!scopedTicket.equals(ticketId)) return result("Ticket is outside the authorized scope.", true);
                    try {
                        return result(mapper.writeValueAsString(service.lookup(ticketId, revision)), false);
                    } catch (ResponseStatusException ex) {
                        return result(ex.getReason(), true);
                    } catch (JsonProcessingException ex) {
                        return result("Could not serialize order evidence.", true);
                    }
                }).build();
    }

    private static McpSchema.CallToolResult result(String text, boolean error) {
        return McpSchema.CallToolResult.builder().content(List.of(new McpSchema.TextContent(text))).isError(error).build();
    }

    @Bean
    ServletRegistrationBean<HttpServletStatelessServerTransport> orderMcpEndpoint(
            HttpServletStatelessServerTransport transport) {
        return new ServletRegistrationBean<>(transport, "/mcp");
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> orderMcpAuthorization(
            @Value("${aftercare.evidence.mcp.token}") String token) {
        if (token.length() < 32 || token.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Set a private MCP token with at least 32 characters.");
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        var filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                if (request.getHeader("Origin") != null) {
                    response.sendError(HttpServletResponse.SC_FORBIDDEN);
                    return;
                }
                String header = request.getHeader("Authorization");
                if (header == null || !MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8))) {
                    response.setHeader("WWW-Authenticate", "Bearer");
                    response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(filter);
        registration.addUrlPatterns("/mcp");
        return registration;
    }
}
