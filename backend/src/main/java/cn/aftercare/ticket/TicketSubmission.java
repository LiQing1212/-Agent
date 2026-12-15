package cn.aftercare.ticket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

record TicketSubmission(String scope, String key, String fingerprint) {
    static TicketSubmission from(ObjectMapper mapper, String scope, String key, long revision, Ticket.Details details) {
        if (key == null) return null;
        if (!key.matches("[a-zA-Z0-9._:-]{1,100}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "提交标识格式无效。");
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] body = mapper.writeValueAsBytes(List.of(revision, details));
            return new TicketSubmission(scope, key, HexFormat.of().formatHex(digest.digest(body)));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Could not fingerprint ticket submission", ex);
        }
    }

    String storageKey() {
        return scope + "/" + key;
    }

    record Saved(String fingerprint, Ticket ticket) {
        Ticket replay(TicketSubmission request) {
            if (!fingerprint.equals(request.fingerprint())) {
                throw new TicketApiErrors.TicketConflict("IDEMPOTENCY_CONFLICT", "同一提交标识对应了不同内容。", null);
            }
            return ticket;
        }
    }
}
