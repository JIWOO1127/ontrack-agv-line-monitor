package com.sfaas3.team3.alert.controller;

import com.sfaas3.team3.alert.service.AlertBriefingService;
import com.sfaas3.team3.alert.service.AlertBriefingService.Briefing;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.alert.service.AlertSpeechService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnExpression("${ontrack.tracking.enabled:true} and ${ontrack.alert.enabled:true}")
public class AlertBriefingController {

    private final AlertService alerts;
    private final AlertBriefingService briefings;
    private final AlertSpeechService speech;

    public AlertBriefingController(AlertService alerts, AlertBriefingService briefings, AlertSpeechService speech) {
        this.alerts = alerts;
        this.briefings = briefings;
        this.speech = speech;
    }

    @PostMapping("/api/recommendations/{id}/briefings")
    public Briefing create(@PathVariable long id, @RequestBody BriefingRequest request) {
        return briefings.create(alerts.get(id), request.language());
    }

    @GetMapping("/api/recommendations/{id}/briefings/audio")
    public ResponseEntity<byte[]> audio(@PathVariable long id, @RequestParam String language) {
        Briefing briefing = briefings.create(alerts.get(id), language);
        return speech.synthesize(language, briefing.text())
                .map(bytes -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(MediaType.parseMediaType("audio/wav")).body(bytes))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    public record BriefingRequest(String language) {
    }
}
