package io.github.casedesk;

import java.time.Instant;
import java.util.UUID;

record Report(long id, UUID accusedId, String accused, UUID reporterId, String reporter,
              String reason, Status status, String assigned, Instant filedAt) {
    enum Status {
        OPEN, CLAIMED, HANDLED
    }

    Report assign(Status nextStatus, String staffName) {
        return new Report(id, accusedId, accused, reporterId, reporter, reason, nextStatus, staffName, filedAt);
    }
}
