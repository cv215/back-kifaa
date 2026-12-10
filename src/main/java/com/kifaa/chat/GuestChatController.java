package com.kifaa.chat;

import com.kifaa.chat.GuestChatService.GuestMessage;
import com.kifaa.chat.GuestChatService.GuestSession;
import com.kifaa.chat.GuestChatService.StartInput;
import com.kifaa.chat.GuestChatService.Started;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service client sans compte (page Contact). Le visiteur s'identifie par le jeton reçu au démarrage,
 * envoyé dans l'en-tête X-Guest-Token (jamais dans l'adresse).
 */
@RestController
@RequestMapping("/api/v1/public/support-chat")
@Tag(name = "Service client visiteurs")
public class GuestChatController {

    public record StartRequest(@NotBlank @Size(max = 100) String firstName, @Size(max = 190) String email, @Size(max = 30) String phone,
                               boolean notifyEmail, @Size(max = 10) String language,
                               @NotBlank @Size(max = ChatService.MAX_BODY) String message) {
    }

    public record SendRequest(@NotBlank @Size(max = ChatService.MAX_BODY) String body) {
    }

    private final GuestChatService guests;

    public GuestChatController(GuestChatService guests) {
        this.guests = guests;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Started start(@Valid @RequestBody StartRequest r, HttpServletRequest request) {
        return guests.start(new StartInput(r.firstName(), r.email(), r.phone(), r.notifyEmail(), r.language(), r.message()),
                request.getRemoteAddr());
    }

    @GetMapping
    public GuestSession thread(@RequestHeader(name = "X-Guest-Token", required = false) String token,
                               @RequestParam(required = false) Long after) {
        return guests.guestThread(token, after);
    }

    @PostMapping("/messages")
    public GuestMessage send(@RequestHeader(name = "X-Guest-Token", required = false) String token, @Valid @RequestBody SendRequest r) {
        return guests.guestSend(token, r.body());
    }
}
