package com.patbaumgartner.javaaktuell.jobrunr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;

import com.patbaumgartner.javaaktuell.jobrunr.ticket.TicketJob;
import org.jobrunr.jobs.context.JobContext;
import org.jobrunr.jobs.states.StateName;
import org.jobrunr.scheduling.JobScheduler;
import org.jobrunr.storage.StorageProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.docker.compose.enabled=false",
        "jobrunr.dashboard.enabled=false"
})
@AutoConfigureRestTestClient
class TicketDemoApplicationTest {
    @Autowired
    private RestTestClient http;

    @Autowired
    private JdbcClient database;

    @Autowired
    private JobScheduler scheduler;

    @Autowired
    private StorageProvider storage;

    @Test
    void assignsTheTicketOnTheFirstAttemptWhenTheResponseArrives() {
        UUID run = start(false);
        assertCompleted(run, 1, 0);
    }

    @Test
    void aLostResponseRetriesTheHttpCallWithoutIssuingAnotherTicket() {
        UUID run = start(true);
        assertCompleted(run, 2, 1);
    }

    @Test
    void aDifferentTicketWithTheSameKeyFailsWithoutRetrying() {
        UUID id = UUID.randomUUID();
        database.sql("INSERT INTO demo_registration (id, lose_response) VALUES (?, false)")
                .param(id).update();
        Long existing = database.sql("""
                INSERT INTO demo_ticket (registration_id, spec_hash) VALUES (?, 'different-content')
                RETURNING ticket_no
                """).param(id).query(Long.class).single();

        scheduler.<TicketJob>enqueue(id, job -> job.issue(id, JobContext.Null));

        await().atMost(Duration.ofSeconds(35)).untilAsserted(() -> {
            var job = storage.getJobById(id);
            assertThat(job.getState()).isEqualTo(StateName.FAILED);
            assertThat(job.getJobStates().stream().map(state -> state.getName()))
                    .doesNotContain(StateName.SCHEDULED);
        });
        var issued = database.sql("SELECT ticket_no FROM demo_ticket WHERE registration_id = ?")
                .param(id).query(Long.class).list();
        assertThat(issued).containsExactly(existing);
    }

    @Test
    void servesTheDemoAndItsClientScript() {
        http.get().uri("/").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(page -> assertThat(page).contains(
                        "Wiederaufnehmbare Hintergrundjobs mit JobRunr",
                        "Verbindungsabbruch nach dem Commit", "Job-History"));
        http.get().uri("/demo.js").exchange().expectStatus().isOk();
    }

    @Test
    void anUnknownRunIsNotFound() {
        http.get().uri("/api/runs/{id}", UUID.randomUUID()).exchange()
                .expectStatus().isNotFound();
    }

    private UUID start(boolean loseResponse) {
        var accepted = http.post().uri("/api/runs?loseResponse={lose}", loseResponse).exchange()
                .expectStatus().isAccepted()
                .expectHeader().exists(HttpHeaders.LOCATION)
                .expectBody(Accepted.class).returnResult().getResponseBody();
        return accepted.id();
    }

    private void assertCompleted(UUID id, int requests, int failures) {
        await().atMost(Duration.ofSeconds(35)).untilAsserted(() -> http.get().uri("/api/runs/{id}", id).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.state").isEqualTo("SUCCEEDED")
                .jsonPath("$.failedAttempts").isEqualTo(failures)
                .jsonPath("$.ticket.preparations").isEqualTo(1)
                .jsonPath("$.ticket.requests").isEqualTo(requests)
                .jsonPath("$.ticket.assignedTicket").isNotEmpty());

        var issued = database.sql("SELECT ticket_no FROM demo_ticket WHERE registration_id = ?")
                .param(id).query(Long.class).list();
        var assigned = database.sql("SELECT ticket_no FROM demo_registration WHERE id = ?")
                .param(id).query(Long.class).single();
        assertThat(issued).containsExactly(assigned);
    }

    record Accepted(UUID id) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18-alpine");
        }
    }
}
