package com.kifaa.notification.push;

import com.kifaa.identityaccess.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Abonnement de l'appareil aux notifications push (utilisateur connecté). */
@RestController
@RequestMapping("/api/v1/push")
@Tag(name = "Notifications push")
public class PushController {

    public record Keys(@NotBlank @Size(max = 200) String p256dh, @NotBlank @Size(max = 100) String auth) {
    }

    public record SubscribeRequest(@NotBlank @Size(max = 1000) String endpoint, @NotNull @Valid Keys keys) {
    }

    public record EndpointRequest(@NotBlank @Size(max = 1000) String endpoint) {
    }

    private final WebPushService service;

    public PushController(WebPushService service) {
        this.service = service;
    }

    @GetMapping("/public-key")
    public Map<String, String> publicKey() {
        return Map.of("publicKey", service.publicKey());
    }

    @PostMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(@Valid @RequestBody SubscribeRequest r, @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String ua) {
        service.subscribe(CurrentUser.id(), r.endpoint(), r.keys().p256dh(), r.keys().auth(), ua);
    }

    /** Vérifie que cet appareil est bien abonné pour l'utilisateur connecté. */
    @PostMapping("/subscriptions/status")
    public Map<String, Boolean> status(@Valid @RequestBody EndpointRequest r) {
        return Map.of("subscribed", service.hasSubscription(CurrentUser.id(), r.endpoint()));
    }

    /** Notification d'essai envoyée aux appareils de l'utilisateur connecté (et à eux seuls). */
    @PostMapping("/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void test(@RequestParam(defaultValue = "fr") String lang) {
        boolean en = "en".equalsIgnoreCase(lang);
        service.sendToUser(CurrentUser.id(), new WebPushService.Message("KIFAA",
                en ? "Notifications are on: you will be alerted even when KIFAA is closed."
                   : "Notifications activées : vous serez prévenu même quand KIFAA est fermé.",
                "/app/security", "kifaa-test"));
    }

    @PostMapping("/subscriptions/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(@Valid @RequestBody EndpointRequest r) {
        service.unsubscribe(CurrentUser.id(), r.endpoint());
    }
}
