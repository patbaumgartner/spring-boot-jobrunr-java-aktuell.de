package com.patbaumgartner.javaaktuell.jobrunr.ticket;

import java.util.UUID;

import org.jobrunr.jobs.context.JobContext;
import org.jobrunr.jobs.states.FailedState;
import org.jobrunr.scheduling.JobScheduler;
import org.jobrunr.storage.JobNotFoundException;
import org.jobrunr.storage.StorageProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api/runs")
class TicketApi {
    private final JobScheduler scheduler;
    private final StorageProvider storage;
    private final TicketRuns runs;

    TicketApi(JobScheduler scheduler, StorageProvider storage, TicketRuns runs) {
        this.scheduler = scheduler;
        this.storage = storage;
        this.runs = runs;
    }

    @PostMapping
    ResponseEntity<AcceptedRun> start(@RequestParam boolean loseResponse, UriComponentsBuilder uris) {
        UUID id = UUID.randomUUID();
        runs.register(id, loseResponse);
        scheduler.<TicketJob>enqueue(id, job -> job.issue(id, JobContext.Null));
        return ResponseEntity.accepted().location(uris.path("/api/runs/{id}").build(id))
                .body(new AcceptedRun(id));
    }

    @GetMapping("/{id}")
    ResponseEntity<RunStatus> status(@PathVariable UUID id) {
        var job = storage.getJobById(id);
        var failedAttempts = job.getJobStatesOfType(FailedState.class).count();
        return ResponseEntity.of(runs.find(id)
                .map(run -> new RunStatus(id, job.getState().name(), failedAttempts, run)));
    }

    @ExceptionHandler(JobNotFoundException.class)
    ProblemDetail jobNotFound() {
        return ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    }

    record AcceptedRun(UUID id) {
    }

    record RunStatus(UUID id, String state, long failedAttempts, TicketRuns.Run ticket) {
    }
}
