package com.kifaa.messaging;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.kyc.service.KycService.FileContent;
import com.kifaa.messaging.MessagingService.Upload;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Tag(name = "Messages")
public class MessagingController {

    public record AttachmentView(Long id, String filename, String contentType, long sizeBytes) {
    }

    public record MessageView(Long id, String senderCode, boolean mine, String body, Instant createdAt,
                              List<AttachmentView> attachments) {
    }

    private final MessagingService service;
    private final com.kifaa.identityaccess.repository.UserRepository users;

    public MessagingController(MessagingService service, com.kifaa.identityaccess.repository.UserRepository users) {
        this.service = service;
        this.users = users;
    }

    @GetMapping("/api/v1/transactions/{id}/messages")
    public List<MessageView> list(@PathVariable Long id, @RequestParam(defaultValue = "0") long after) {
        var me = CurrentUser.get();
        var thread = service.thread(me.id(), me.hasPermission("TX_READ_ALL"), id, after);
        Map<Long, String> codes = new java.util.HashMap<>();
        return thread.messages().stream().map(m -> new MessageView(m.getId(),
                codes.computeIfAbsent(m.getSenderUserId(), uid -> users.findById(uid).map(u -> u.getUserCode()).orElse("?")),
                m.getSenderUserId().equals(me.id()), m.getBody(), m.getCreatedAt(),
                thread.attachments().getOrDefault(m.getId(), List.of()).stream()
                        .map(a -> new AttachmentView(a.getId(), a.getOriginalFilename(), a.getContentType(), a.getSizeBytes())).toList()))
                .toList();
    }

    @PostMapping(value = "/api/v1/transactions/{id}/messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Long> post(@PathVariable Long id, @RequestParam(value = "body", required = false) String body,
                                  @RequestParam(value = "files", required = false) List<MultipartFile> files) throws IOException {
        List<Upload> uploads = new ArrayList<>();
        if (files != null) {
            if (files.size() > MessagingService.MAX_FILES) {
                throw com.kifaa.shared.error.BusinessException.badRequest("TOO_MANY_ATTACHMENTS", "Too many attachments");
            }
            for (MultipartFile f : files) {
                uploads.add(new Upload(f.getOriginalFilename(), f.getBytes()));
            }
        }
        return Map.of("id", service.post(CurrentUser.id(), id, body, uploads).getId());
    }

    @PostMapping("/api/v1/transactions/{id}/messages/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@PathVariable Long id) {
        service.markRead(CurrentUser.id(), id);
    }

    /** Nombre de messages non lus, par identifiant de transaction. */
    @GetMapping("/api/v1/messages/unread")
    public Map<Long, Long> unread() {
        return service.unread(CurrentUser.id());
    }

    @GetMapping("/api/v1/transactions/{id}/messages/attachments/{attachmentId}")
    public ResponseEntity<byte[]> attachment(@PathVariable Long id, @PathVariable Long attachmentId) {
        var me = CurrentUser.get();
        FileContent f = service.attachment(me.id(), me.hasPermission("TX_READ_ALL"), id, attachmentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(f.filename() == null ? "piece-jointe" : f.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(f.data());
    }
}
