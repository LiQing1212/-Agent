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
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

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
                                         WarrantyEvidenceService warranty, InventoryEvidenceService inventory,
                                         DeviceDocumentService documents, ObjectMapper mapper,
                                         @Value("${aftercare.evidence.mcp.ticket-id}") UUID scopedTicket) {
        if (scopedTicket == null) throw new IllegalArgumentException("Configure the ticket UUID granted to the MCP tool.");
        var schema = new McpSchema.JsonSchema("object", Map.of(
                "ticketId", Map.of("type", "string", "format", "uuid"),
                "revision", Map.of("type", "integer", "minimum", 1)),
                List.of("ticketId", "revision"), false, null, null);
        var tool = McpSchema.Tool.builder().name("lookup_order").inputSchema(schema)
                .description("Look up the saved order identifiers of the authorized ticket and record evidence.").build();
        var warrantySchema = new McpSchema.JsonSchema("object", Map.of(
                "ticketId", Map.of("type", "string", "format", "uuid"),
                "revision", Map.of("type", "integer", "minimum", 1),
                "orderEvidenceId", Map.of("type", "string", "format", "uuid"),
                "reportedOn", Map.of("type", "string", "format", "date")),
                List.of("ticketId", "revision", "reportedOn"), false, null, null);
        var warrantyTool = McpSchema.Tool.builder().name("check_warranty").inputSchema(warrantySchema)
                .description("Evaluate the demo warranty using confirmed order evidence in the authorized ticket.").build();
        var inventorySchema = new McpSchema.JsonSchema("object", Map.of(
                "ticketId", Map.of("type", "string", "format", "uuid"),
                "revision", Map.of("type", "integer", "minimum", 1),
                "partNumber", Map.of("type", "string", "minLength", 1, "maxLength", 64),
                "warehouseCode", Map.of("type", "string")),
                List.of("ticketId", "revision", "partNumber", "warehouseCode"), false, null, null);
        var inventoryTool = McpSchema.Tool.builder().name("read_part_inventory").inputSchema(inventorySchema)
                .description("Read demo stock for a part and authorized warehouse using the saved ticket model.").build();
        var documentSchema = new McpSchema.JsonSchema("object", Map.of(
                "ticketId", Map.of("type", "string", "format", "uuid"),
                "revision", Map.of("type", "integer", "minimum", 1),
                "searchText", Map.of("type", "string", "minLength", 1, "maxLength", 200)),
                List.of("ticketId", "revision", "searchText"), false, null, null);
        var documentTool = McpSchema.Tool.builder().name("search_device_documents").inputSchema(documentSchema)
                .description("Find versioned device document citations for the authorized ticket's saved model.").build();
        return McpServer.sync(transport).serverInfo("aftercare-order-evidence", "0.1.0")
                .toolCall(tool, (context, request) -> call(request, scopedTicket, mapper, service::lookup))
                .toolCall(warrantyTool, (context, request) -> call(request, scopedTicket, mapper, (id, revision) -> {
                    var arguments = request.arguments();
                    String ref = (String) arguments.get("orderEvidenceId");
                    return warranty.check(id, revision, ref == null ? null : UUID.fromString(ref),
                            LocalDate.parse((String) arguments.get("reportedOn")));
                }))
                .toolCall(inventoryTool, (context, request) -> call(request, scopedTicket, mapper, (id, revision) -> {
                    var arguments = request.arguments();
                    if (!(arguments.get("partNumber") instanceof String part)
                            || !(arguments.get("warehouseCode") instanceof String warehouse)) {
                        throw new IllegalArgumentException("Missing part number or warehouse code.");
                    }
                    return inventory.lookup(id, revision, part, warehouse);
                }))
                .toolCall(documentTool, (context, request) -> call(request, scopedTicket, mapper, (id, revision) -> {
                    if (!(request.arguments().get("searchText") instanceof String text)) {
                        throw new IllegalArgumentException("Missing search text.");
                    }
                    return documents.search(id, revision, text);
                })).build();
    }

    private static McpSchema.CallToolResult call(McpSchema.CallToolRequest request, UUID scopedTicket,
                                                 ObjectMapper mapper, BiFunction<UUID, Long, ?> handler) {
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
            return result(mapper.writeValueAsString(handler.apply(ticketId, revision)), false);
        } catch (ResponseStatusException ex) {
            return result(ex.getReason(), true);
        } catch (IllegalArgumentException | DateTimeException ex) {
            return result("Invalid tool arguments.", true);
        } catch (JsonProcessingException ex) {
            return result("Could not serialize evidence.", true);
        }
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
