package com.patbaumgartner.javaaktuell.jobrunr.ticket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

@Component
// JDK HttpServer instead of a controller: only it can drop the connection after
// the commit without any response
class TicketIssuer {
    private final TicketRuns runs;
    private final HttpServer server;

    TicketIssuer(TicketRuns runs) throws IOException {
        this.runs = runs;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tickets", this::issue);
        server.start();
    }

    URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/tickets");
    }

    private void issue(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            UUID id;
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if (key == null) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException invalidKey) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            var run = runs.find(id);
            if (run.isEmpty()) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            byte[] ticket = exchange.getRequestBody().readNBytes(1025);
            if (ticket.length > 1024) {
                exchange.sendResponseHeaders(413, -1);
                return;
            }
            var result = runs.issue(id, checksum(ticket));
            if (result.isEmpty()) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            var receipt = result.orElseThrow();
            if (run.orElseThrow().loseResponse() && receipt.requests() == 1) {
                // The database commit has completed. Close the socket before sending HTTP
                // headers.
                return;
            }
            byte[] response = Long.toString(receipt.number()).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    static String checksum(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required", error);
        }
    }

    @PreDestroy
    void close() {
        server.stop(0);
    }
}
