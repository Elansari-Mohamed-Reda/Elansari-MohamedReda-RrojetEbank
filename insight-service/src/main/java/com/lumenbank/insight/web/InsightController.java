package com.lumenbank.insight.web;

import com.lumenbank.insight.service.DashboardService;
import com.lumenbank.insight.web.dto.InsightDtos.DashboardResponse;
import com.lumenbank.insight.web.dto.InsightDtos.EventLogResponse;
import com.lumenbank.insight.web.dto.InsightDtos.ProjectionStatusResponse;
import com.lumenbank.insight.web.dto.InsightDtos.RequestTimelineResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/insights")
@PreAuthorize("hasAuthority('ADVISOR')")
public class InsightController {

    private final DashboardService dashboardService;

    public InsightController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/dashboard")
    public DashboardResponse dashboard(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return dashboardService.dashboard(from, to);
    }

    @GetMapping("/events")
    public List<EventLogResponse> recentEvents(@RequestParam(defaultValue = "25") int limit) {
        return dashboardService.recentEvents(limit);
    }

    @GetMapping("/requests/{reference}/timeline")
    public RequestTimelineResponse timeline(@PathVariable String reference) {
        return dashboardService.timeline(reference);
    }

    @GetMapping("/status")
    public ProjectionStatusResponse status() {
        return dashboardService.status();
    }
}
