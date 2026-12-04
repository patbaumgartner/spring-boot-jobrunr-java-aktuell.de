package com.patbaumgartner.javaaktuell.jobrunr.ticket;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class TicketRuns {
    private final JdbcClient db;

    TicketRuns(JdbcClient db) {
        this.db = db;
    }

    void register(UUID id, boolean loseResponse) {
        db.sql("INSERT INTO demo_registration (id, lose_response) VALUES (?, ?)")
            .params(id, loseResponse)
            .update();
    }

    void recordPreparation(UUID id) {
        db.sql("UPDATE demo_registration SET preparations = preparations + 1 WHERE id = ?")
            .param(id)
            .update();
    }

    void assign(UUID id, long ticketNumber) {
        int updated = db.sql("""
            UPDATE demo_registration SET ticket_no = ?
            WHERE id = ? AND (ticket_no IS NULL OR ticket_no = ?)
            """).params(ticketNumber, id, ticketNumber).update();
        if (updated != 1) {
            throw new IllegalStateException("Ticket number conflicts with the existing registration");
        }
    }

    Optional<Receipt> issue(UUID id, String hash) {
        return db.sql("""
            INSERT INTO demo_ticket (registration_id, spec_hash) VALUES (?, ?)
            ON CONFLICT (registration_id) DO UPDATE SET requests = demo_ticket.requests + 1
            WHERE demo_ticket.spec_hash = EXCLUDED.spec_hash
            RETURNING ticket_no, requests
            """).params(id, hash)
            .query((row, number) -> new Receipt(row.getLong("ticket_no"), row.getInt("requests")))
            .optional();
    }

    Optional<Run> find(UUID id) {
        return db.sql("""
            SELECT r.lose_response, r.preparations, r.ticket_no AS assigned_ticket,
                   t.ticket_no AS issued_ticket, COALESCE(t.requests, 0) AS requests
            FROM demo_registration r LEFT JOIN demo_ticket t ON r.id = t.registration_id
            WHERE r.id = ?
            """).param(id)
            .query((row, number) -> new Run(
                row.getBoolean("lose_response"),
                row.getInt("preparations"),
                row.getObject("assigned_ticket", Long.class),
                row.getObject("issued_ticket", Long.class),
                row.getInt("requests")))
            .optional();
    }

    record Receipt(long number, int requests) {}
    record Run(boolean loseResponse, int preparations, Long assignedTicket, Long issuedTicket, int requests) {}
}
