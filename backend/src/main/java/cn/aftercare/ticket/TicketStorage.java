package cn.aftercare.ticket;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

interface TicketStorage {
    List<Ticket> list();

    Ticket find(UUID id);

    void append(TicketRevision snapshot, long expectedRevision);

    List<TicketRevision> revisions(UUID id, Long before, int limit);

    static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "工单已更新，请读取最新版本后再编辑。");
    }

    static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "工单存储暂不可用，请稍后重试。", cause);
    }
}
