package com.kifaa.leads;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.leads.LeadService.BatchResult;
import com.kifaa.leads.LeadService.LeadInput;
import com.kifaa.leads.LeadService.LeadView;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Prospects")
public class LeadController {

    public record LeadRequest(@Size(max = 100) String visitorId, @Size(max = 100) String firstName, @Size(max = 190) String email,
                              @Size(max = 30) String phone, boolean consentEmail, boolean consentWhatsapp,
                              @Size(max = 10) String language, @Size(max = 300) String path) {
    }

    public record TokenRequest(@NotBlank @Size(max = 100) String token) {
    }

    public record EmailRequest(@NotEmpty List<Long> ids, @NotBlank @Size(max = 200) String subject, @NotBlank @Size(max = 5000) String body) {
    }

    public record WhatsappRequest(@NotBlank @Size(max = 1500) String message) {
    }

    private final LeadService leads;

    public LeadController(LeadService leads) {
        this.leads = leads;
    }

    @GetMapping("/api/v1/public/leads/consent")
    public Map<String, String> consentText() {
        return Map.of("text", LeadService.CONSENT_TEXT);
    }

    @PostMapping("/api/v1/public/leads")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void capture(@Valid @RequestBody LeadRequest r) {
        leads.capture(new LeadInput(r.visitorId(), r.firstName(), r.email(), r.phone(), r.consentEmail(), r.consentWhatsapp(),
                r.language(), r.path()));
    }

    @PostMapping("/api/v1/public/leads/unsubscribe")
    public Map<String, Boolean> unsubscribe(@Valid @RequestBody TokenRequest r) {
        return Map.of("done", leads.unsubscribe(r.token()));
    }

    /** Lien « Confirmer mon adresse » de l'e-mail de double opt-in. */
    @PostMapping("/api/v1/public/leads/confirm")
    public Map<String, Boolean> confirm(@Valid @RequestBody TokenRequest r) {
        return Map.of("done", leads.confirmEmail(r.token()));
    }

    /** Renvoi du lien de confirmation par un agent (au plus une fois par 24 h, 3 envois au total). */
    @PostMapping("/api/v1/admin/leads/{id}/confirm-email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public void requestConfirmation(@PathVariable Long id) {
        leads.requestConfirmation(CurrentUser.id(), id);
    }

    @GetMapping("/api/v1/admin/leads")
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public Map<String, Object> list(@RequestParam(defaultValue = "toContact") String filter, @RequestParam(required = false) String q) {
        List<LeadView> l = leads.list(filter, q);
        return Map.of("counts", leads.counts(), "leads", l);
    }

    @PostMapping("/api/v1/admin/leads/email")
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public BatchResult email(@Valid @RequestBody EmailRequest r) {
        return leads.sendEmail(CurrentUser.id(), r.ids(), r.subject(), r.body());
    }

    @PostMapping("/api/v1/admin/leads/{id}/whatsapp")
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public Map<String, String> whatsapp(@PathVariable Long id, @Valid @RequestBody WhatsappRequest r) {
        return Map.of("url", leads.whatsappLink(CurrentUser.id(), id, r.message()));
    }

    @PostMapping("/api/v1/admin/leads/{id}/opt-out")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public void optOut(@PathVariable Long id) {
        leads.optOut(CurrentUser.id(), id);
    }

    @DeleteMapping("/api/v1/admin/leads/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('LEADS_MANAGE')")
    public void delete(@PathVariable Long id) {
        leads.delete(CurrentUser.id(), id);
    }
}
