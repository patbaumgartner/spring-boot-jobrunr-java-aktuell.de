package com.patbaumgartner.javaaktuell.jobrunr.ticket;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.jobrunr.JobRunrException;
import org.jobrunr.jobs.annotations.Job;
import org.jobrunr.jobs.context.JobContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class TicketJob {
    private final TicketIssuer issuer;
    private final TicketRuns runs;
    private final RestClient client;

    TicketJob(TicketIssuer issuer, TicketRuns runs, RestClient.Builder http) {
        this.issuer = issuer;
        this.runs = runs;
        this.client = http.build();
    }

    @Job(name = "Konferenzticket %0", retries = 2)
    public void issue(UUID id, JobContext context) {
        byte[] ticket = ("Tagespass\n" + id).getBytes(StandardCharsets.UTF_8);
        String hash = context.runStepOnce("prepare-pass", () -> {
            runs.recordPreparation(id);
            return TicketIssuer.checksum(ticket);
        });
        Long number = context.runStepOnce("issue-ticket", () -> requestTicket(id, ticket, hash));
        context.runStepOnce("assign-ticket", () -> runs.assign(id, number));
    }

    private Long requestTicket(UUID id, byte[] ticket, String hash) {
        if (!TicketIssuer.checksum(ticket).equals(hash)) {
            throw new JobRunrException("Die vorbereiteten Ticketdaten haben sich geändert", true);
        }
        String number = client.post()
                .uri(issuer.uri())
                .header("Idempotency-Key", id.toString())
                .body(ticket)
                .retrieve()
                .onStatus(status -> status.isSameCodeAs(HttpStatus.CONFLICT), (request, response) -> {
                    throw new JobRunrException("Ticketinhalt weicht ab", true);
                })
                .body(String.class);
        return Long.valueOf(number);
    }
}
