package com.kifaa.identityaccess.web;

import com.kifaa.identityaccess.domain.Permission;
import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.service.StaffAdminService.CreatedStaff;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.api.PageResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Admin - users")
public class AdminUserController {

    public record AdminUserView(Long id, String userCode, String email, String phone, String accountType,
                                String status, Set<String> roles, boolean emailVerified, boolean phoneVerified,
                                String kycStatus, Instant createdAt, boolean loginBlocked, Instant lockedUntil, Instant lastSeenAt,
                                String fullName) {
    }

    public record RolesRequest(@NotEmpty Set<String> roles) {
    }

    public record SessionView(Long id, String ipAddress, String userAgent, Instant createdAt, Instant lastUsedAt, Instant revokedAt) {
    }

    public record StaffDetail(AdminUserView user, String firstName, String lastName, List<SessionView> sessions) {
    }

    public record ActivityView(Long id, String action, String entityType, String entityId, String details, String ipAddress,
                               Instant createdAt) {
    }

    public record UnblockRequest(@NotBlank @Size(max = 300) String reason) {
    }

    public record CreateStaffRequest(@NotBlank @Email String email, @NotBlank String phone,
                                     @NotBlank @Size(max = 100) String firstName, @NotBlank @Size(max = 100) String lastName,
                                     @NotEmpty Set<String> roles) {
    }

    public record StatusRequest(@NotNull User.Status status, @NotBlank @Size(max = 300) String reason) {
    }

    public record RoleView(String code, String name, String description, Set<String> permissions) {
    }

    private final StaffAdminService service;
    private final KycStatusPort kyc;
    private final com.kifaa.identityaccess.repository.UserProfileRepository profiles;

    public AdminUserController(StaffAdminService service, KycStatusPort kyc,
                               com.kifaa.identityaccess.repository.UserProfileRepository profiles) {
        this.service = service;
        this.kyc = kyc;
        this.profiles = profiles;
    }

    private static String fullName(com.kifaa.identityaccess.domain.UserProfile p) {
        if (p == null) {
            return null;
        }
        String n = ((p.getFirstName() == null ? "" : p.getFirstName()) + " " + (p.getLastName() == null ? "" : p.getLastName())).trim();
        return n.isEmpty() ? null : n;
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('USER_READ')")
    public PageResponse<AdminUserView> users(@RequestParam(required = false) String q,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        var p = service.search(q, PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt")));
        java.util.Map<Long, String> names = new java.util.HashMap<>();
        profiles.findByUserIdIn(p.getContent().stream().map(User::getId).toList())
                .forEach(pr -> names.put(pr.getUserId(), fullName(pr)));
        return PageResponse.of(p, u -> new AdminUserView(u.getId(), u.getUserCode(), u.getEmail(), u.getPhone(),
                u.getAccountType().name(), u.getStatus().name(),
                u.getRoles().stream().map(Role::getCode).collect(Collectors.toSet()),
                u.isEmailVerified(), u.isPhoneVerified(), kyc.latestStatus(u.getId()), u.getCreatedAt(),
                u.isLoginBlocked(), u.getLockedUntil(), u.getLastSeenAt(), names.get(u.getId())));
    }

    private AdminUserView view(User u) {
        return new AdminUserView(u.getId(), u.getUserCode(), u.getEmail(), u.getPhone(), u.getAccountType().name(),
                u.getStatus().name(), u.getRoles().stream().map(Role::getCode).collect(Collectors.toSet()), u.isEmailVerified(),
                u.isPhoneVerified(), null, u.getCreatedAt(), u.isLoginBlocked(), u.getLockedUntil(), u.getLastSeenAt(),
                fullName(profiles.findByUserId(u.getId()).orElse(null)));
    }

    /** Fiche d'un membre du personnel : rôles, statut, sessions et appareils récents. */
    @GetMapping("/staff/{id}")
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public StaffDetail staffDetail(@PathVariable Long id) {
        User u = service.staffMember(id);
        var p = service.profile(id);
        List<SessionView> s = service.sessionsOf(id).stream().limit(20).map(x -> new SessionView(x.getId(), x.getIpAddress(),
                x.getUserAgent(), x.getCreatedAt(), x.getLastUsedAt(), x.getRevokedAt())).toList();
        return new StaffDetail(view(u), p == null ? null : p.getFirstName(), p == null ? null : p.getLastName(), s);
    }

    /** Tout ce qu'a fait ce membre du personnel : actions, pages consultées (filter = actions | views | all). */
    @GetMapping("/staff/{id}/activity")
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public PageResponse<ActivityView> staffActivity(@PathVariable Long id, @RequestParam(defaultValue = "all") String filter,
                                                    @RequestParam(defaultValue = "0") int page) {
        service.staffMember(id);
        return PageResponse.of(service.activity(id, filter, PageRequest.of(page, 50)), a -> new ActivityView(a.getId(), a.getAction(),
                a.getEntityType(), a.getEntityId(), a.getDetails(), a.getIpAddress(), a.getCreatedAt()));
    }

    @PutMapping("/staff/{id}/roles")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public void updateRoles(@PathVariable Long id, @Valid @RequestBody RolesRequest r) {
        service.updateStaffRoles(CurrentUser.id(), id, r.roles());
    }

    /** Retire définitivement l'accès d'un membre du personnel (motif obligatoire). */
    @PostMapping("/staff/{id}/remove-access")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public void removeAccess(@PathVariable Long id, @Valid @RequestBody UnblockRequest r) {
        service.removeStaffAccess(CurrentUser.id(), id, r.reason());
    }

    @PostMapping("/staff")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public CreatedStaff createStaff(@Valid @RequestBody CreateStaffRequest r) {
        return service.createStaff(CurrentUser.id(), r.email(), r.phone(), r.firstName(), r.lastName(), r.roles());
    }

    /** Nouveau mot de passe provisoire envoyé par e-mail à un membre du personnel (réservé au super administrateur). */
    @PostMapping("/staff/{id}/reset-password")
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public CreatedStaff resetStaffPassword(@PathVariable Long id) {
        return service.resetStaffPassword(CurrentUser.id(), id);
    }

    @PutMapping("/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public void setStatus(@PathVariable Long id, @Valid @RequestBody StatusRequest r) {
        service.setStatus(CurrentUser.id(), id, r.status(), r.reason(), CurrentUser.get().hasPermission("STAFF_MANAGE"));
    }

    @PostMapping("/users/{id}/unblock-login")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    public void unblockLogin(@PathVariable Long id, @Valid @RequestBody UnblockRequest r) {
        service.unblockLogin(CurrentUser.id(), id, r.reason());
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('STAFF_MANAGE')")
    public List<RoleView> roles() {
        return service.roles().stream().map(r -> new RoleView(r.getCode(), r.getName(), r.getDescription(),
                r.getPermissions().stream().map(Permission::getCode).collect(Collectors.toSet()))).toList();
    }
}
