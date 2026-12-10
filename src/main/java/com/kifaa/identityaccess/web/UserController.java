package com.kifaa.identityaccess.web;

import com.kifaa.identityaccess.domain.User.Mode;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.PinService;
import com.kifaa.identityaccess.service.ProfilePhotoService;
import com.kifaa.identityaccess.service.UserService;
import com.kifaa.identityaccess.service.UserService.RecipientView;
import com.kifaa.identityaccess.web.AuthDtos.UserSummary;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Validated
@RequestMapping("/api/v1/users")
@Tag(name = "Users")
public class UserController {

    public record ModeRequest(@NotNull Mode mode) {
    }

    public record ProfileRequest(@NotBlank @Size(max = 100) String city, @NotBlank @Pattern(regexp = "^(fr|en)$") String language) {
    }

    public record PinRequest(@NotBlank String currentPassword, @NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    public record SessionView(Long id, String deviceId, String ipAddress, String userAgent, Instant createdAt,
                              Instant lastUsedAt, Instant expiresAt, Instant revokedAt, boolean current) {
    }

    public record DeviceView(Long id, String deviceId, String label, Instant createdAt, Instant lastSeenAt, boolean trusted) {
    }

    private final UserService users;
    private final PinService pins;
    private final ProfilePhotoService photos;

    public UserController(UserService users, PinService pins, ProfilePhotoService photos) {
        this.users = users;
        this.pins = pins;
        this.photos = photos;
    }

    @GetMapping("/me")
    public UserSummary me() {
        return users.me(CurrentUser.id());
    }

    @PutMapping("/me/mode")
    public UserSummary switchMode(@Valid @RequestBody ModeRequest r) {
        return users.switchMode(CurrentUser.id(), r.mode());
    }

    @PutMapping("/me/profile")
    public UserSummary updateProfile(@Valid @RequestBody ProfileRequest r) {
        return users.updateProfile(CurrentUser.id(), r.city().trim(), r.language());
    }

    /** Photo de profil (JPEG, PNG ou WebP) : visible par les partenaires de transaction pour vous identifier. */
    @PostMapping(value = "/me/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UserSummary uploadPhoto(@RequestParam("file") MultipartFile file) throws IOException {
        return photos.upload(CurrentUser.id(), file.getBytes());
    }

    @DeleteMapping("/me/photo")
    public UserSummary removePhoto() {
        return photos.remove(CurrentUser.id());
    }

    @PutMapping("/me/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPin(@Valid @RequestBody PinRequest r) {
        pins.setPin(CurrentUser.id(), r.currentPassword(), r.pin());
    }

    @GetMapping("/me/sessions")
    public List<SessionView> sessions() {
        var me = CurrentUser.get();
        return users.sessions(me.id()).stream().map(s -> new SessionView(s.getId(), s.getDeviceId(), s.getIpAddress(),
                s.getUserAgent(), s.getCreatedAt(), s.getLastUsedAt(), s.getExpiresAt(), s.getRevokedAt(),
                s.getId().equals(me.sessionId()))).toList();
    }

    @GetMapping("/me/devices")
    public List<DeviceView> devices() {
        return users.devices(CurrentUser.id()).stream().map(d -> new DeviceView(d.getId(), d.getDeviceId(),
                d.getLabel(), d.getCreatedAt(), d.getLastSeenAt(), d.isTrusted())).toList();
    }

    @DeleteMapping("/me/devices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeDevice(@PathVariable Long id) {
        users.revokeDevice(CurrentUser.id(), id);
    }

    /** Vérification d'un destinataire avant transfert ou transaction (informations minimales). */
    @GetMapping("/lookup/{userCode}")
    public RecipientView lookup(@PathVariable @Pattern(regexp = "^[A-Za-z0-9]{6,20}$") String userCode) {
        return users.lookupRecipient(CurrentUser.id(), userCode);
    }

    @PostMapping("/me/ping")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void ping() {
        // utilisé par le frontend pour vérifier la validité de la session
    }
}
