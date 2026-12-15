package cn.aftercare.ticket;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {TicketController.class, TicketInvestigationController.class})
class TicketApiErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorBody> status(ResponseStatusException ex) {
        if (ex instanceof TicketConflict conflict) {
            return ResponseEntity.status(ex.getStatusCode())
                    .body(body(conflict.code, ex.getReason(), Map.of(), conflict.currentRevision));
        }
        if (ex instanceof InvestigationUnavailable) {
            return ResponseEntity.status(ex.getStatusCode())
                    .body(body("INVESTIGATION_UNAVAILABLE", ex.getReason(), Map.of(), null));
        }
        String code = switch (ex.getStatusCode().value()) {
            case 400 -> "INVALID_FIELDS";
            case 404 -> "TICKET_NOT_FOUND";
            case 503 -> "SAVE_UNAVAILABLE";
            default -> "REQUEST_FAILED";
        };
        Map<String, String> fields = ex instanceof InvalidField field ? Map.of(field.field, ex.getReason()) : Map.of();
        return ResponseEntity.status(ex.getStatusCode()).body(body(code, ex.getReason(), fields, null));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> malformed(Exception ex) {
        return ResponseEntity.badRequest().body(body("INVALID_FIELDS", "请求字段的格式或取值无效。", Map.of(), null));
    }

    private static ErrorBody body(String code, String message, Map<String, String> fields, Long revision) {
        return new ErrorBody(code, message, UUID.randomUUID().toString(), fields, revision);
    }

    record ErrorBody(String code, String message, String requestId, Map<String, String> fieldErrors, Long currentRevision) {}

    static final class TicketConflict extends ResponseStatusException {
        private final String code;
        private final Long currentRevision;

        TicketConflict(String code, String reason, Long currentRevision) {
            super(HttpStatus.CONFLICT, reason);
            this.code = code;
            this.currentRevision = currentRevision;
        }
    }

    static final class InvalidField extends ResponseStatusException {
        private final String field;

        InvalidField(String field, String reason) {
            super(HttpStatus.BAD_REQUEST, reason);
            this.field = field;
        }
    }

    static final class InvestigationUnavailable extends ResponseStatusException {
        InvestigationUnavailable() {
            super(HttpStatus.SERVICE_UNAVAILABLE, "调查服务暂不可用，已保存的工单仍可查看。");
        }
    }
}
