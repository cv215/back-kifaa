package com.kifaa.messaging;

import com.kifaa.document.FileValidator;
import com.kifaa.document.StorageService;
import com.kifaa.kyc.service.KycService.FileContent;
import com.kifaa.notification.UserNotifier;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.service.TransactionService;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Messagerie entre le client et le fournisseur d'une transaction : texte, photos, vidéos et PDF.
 * Les messages ne sont ni modifiables ni supprimables (preuves en cas de litige). Le personnel autorisé
 * (TX_READ_ALL) peut les lire, sans écrire, et chacune de ses consultations de pièce jointe est journalisée.
 */
@Service
public class MessagingService {

    public static final int MAX_BODY = 2000;
    public static final int MAX_FILES = 5;
    public static final long MAX_VIDEO_BYTES = 25L * 1024 * 1024;

    public record Upload(String filename, byte[] data) {
    }

    public record Thread(List<TransactionMessage> messages, Map<Long, List<MessageAttachment>> attachments) {
    }

    private final TransactionMessageRepository messages;
    private final MessageAttachmentRepository attachments;
    private final MessageReadRepository reads;
    private final TransactionService transactions;
    private final StorageService storage;
    private final UserNotifier notifier;
    private final AuditService audit;
    private final KifaaProperties props;
    private final Clock clock;

    public MessagingService(TransactionMessageRepository messages, MessageAttachmentRepository attachments,
                            MessageReadRepository reads, TransactionService transactions, StorageService storage,
                            UserNotifier notifier, AuditService audit, KifaaProperties props, Clock clock) {
        this.messages = messages;
        this.attachments = attachments;
        this.reads = reads;
        this.transactions = transactions;
        this.storage = storage;
        this.notifier = notifier;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Thread thread(Long userId, boolean canReadAll, Long txId, long afterId) {
        Transaction tx = transactions.getAsParty(userId, txId, canReadAll);
        if (!tx.isParty(userId) && afterId == 0) {
            audit.logIndependent(userId, "TX_MESSAGES_READ", "Transaction", txId, null);
        }
        List<TransactionMessage> list = messages.findTop200ByTransactionIdAndIdGreaterThanOrderByIdAsc(txId, afterId);
        Map<Long, List<MessageAttachment>> byMessage = new HashMap<>();
        if (!list.isEmpty()) {
            for (MessageAttachment a : attachments.findByMessageIdInOrderByIdAsc(list.stream().map(TransactionMessage::getId).toList())) {
                byMessage.computeIfAbsent(a.getMessageId(), k -> new java.util.ArrayList<>()).add(a);
            }
        }
        return new Thread(list, byMessage);
    }

    @Transactional
    public TransactionMessage post(Long userId, Long txId, String body, List<Upload> files) {
        Transaction tx = transactions.getAsParty(userId, txId, false);
        String text = body == null ? null : body.strip();
        if (text != null && text.isEmpty()) {
            text = null;
        }
        if (text == null && files.isEmpty()) {
            throw BusinessException.badRequest("MESSAGE_EMPTY", "Write a message or attach a file");
        }
        if (text != null && text.length() > MAX_BODY) {
            throw BusinessException.badRequest("MESSAGE_TOO_LONG", "Message too long");
        }
        if (files.size() > MAX_FILES) {
            throw BusinessException.badRequest("TOO_MANY_ATTACHMENTS", "Too many attachments");
        }
        // Types et tailles contrôlés avant tout envoi vers le stockage.
        List<String> types = files.stream().map(f -> {
            String type = FileValidator.detectAttachmentType(f.data());
            long max = type.startsWith("video/") ? MAX_VIDEO_BYTES : props.storage().maxUploadBytes();
            if (f.data().length > max) {
                throw BusinessException.badRequest("ATTACHMENT_TOO_LARGE", "Attachment too large");
            }
            return type;
        }).toList();

        Long counterparty = tx.counterpartyOf(userId);
        boolean counterpartyUpToDate = unreadIn(counterparty, txId) == 0;
        Instant now = Instant.now(clock);
        TransactionMessage m = messages.save(new TransactionMessage(txId, userId, text, now));
        for (int i = 0; i < files.size(); i++) {
            Upload f = files.get(i);
            String key = "messages/" + txId + "/" + m.getId() + "/" + UUID.randomUUID();
            storage.putEncrypted(key, f.data());
            attachments.save(new MessageAttachment(m.getId(), txId, key, FileValidator.safeFilename(f.filename()),
                    types.get(i), f.data().length, Hashing.sha256Hex(f.data()), now));
        }
        markRead(userId, txId, m.getId(), now);
        audit.log(userId, "TX_MESSAGE_POSTED", "Transaction", txId, "message=" + m.getId() + " attachments=" + files.size());
        // Un seul e-mail tant que l'autre partie n'a pas lu : pas d'avalanche de notifications.
        if (counterpartyUpToDate) {
            notifier.notifyAt("/app/transactions/" + txId, counterparty, "Nouveau message / New message",
                    tx.getReference(), tx.getReference() + (text != null ? " : " + (text.length() > 120 ? text.substring(0, 119) + "…" : text) : " : 📎"));
        }
        return m;
    }

    @Transactional
    public void markRead(Long userId, Long txId) {
        Transaction tx = transactions.getAsParty(userId, txId, false);
        messages.findFirstByTransactionIdOrderByIdDesc(tx.getId()).ifPresent(last -> markRead(userId, txId, last.getId(), Instant.now(clock)));
    }

    @Transactional(readOnly = true)
    public Map<Long, Long> unread(Long userId) {
        Map<Long, Long> out = new HashMap<>();
        for (Object[] row : messages.unreadByTransaction(userId)) {
            out.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
        }
        return out;
    }

    @Transactional
    public FileContent attachment(Long userId, boolean canReadAll, Long txId, Long attachmentId) {
        Transaction tx = transactions.getAsParty(userId, txId, canReadAll);
        MessageAttachment a = attachments.findById(attachmentId).filter(x -> x.getTransactionId().equals(txId))
                .orElseThrow(() -> BusinessException.notFound("ATTACHMENT_NOT_FOUND", "Not found"));
        if (!tx.isParty(userId)) {
            audit.log(userId, "TX_ATTACHMENT_READ", "MessageAttachment", attachmentId, "tx=" + txId);
        }
        return new FileContent(a.getOriginalFilename(), a.getContentType(), storage.getDecrypted(a.getStorageKey()));
    }

    private long unreadIn(Long userId, Long txId) {
        return unread(userId).getOrDefault(txId, 0L);
    }

    private void markRead(Long userId, Long txId, Long messageId, Instant now) {
        reads.findById(new MessageRead.Key(userId, txId)).ifPresentOrElse(r -> r.advanceTo(messageId, now),
                () -> reads.save(new MessageRead(userId, txId, messageId, now)));
    }
}
