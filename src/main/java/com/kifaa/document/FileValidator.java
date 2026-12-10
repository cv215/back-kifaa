package com.kifaa.document;

import com.kifaa.shared.error.BusinessException;

/**
 * Protection des téléversements : le type est déterminé par les octets du fichier (signature),
 * jamais par l'extension ou l'en-tête Content-Type envoyés par le client.
 */
public final class FileValidator {

    private FileValidator() {
    }

    public static String detectAllowedType(byte[] data, long maxBytes) {
        if (data == null || data.length == 0) {
            throw BusinessException.badRequest("FILE_EMPTY", "Empty file");
        }
        if (data.length > maxBytes) {
            throw BusinessException.badRequest("FILE_TOO_LARGE", "File too large");
        }
        if (startsWith(data, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(data, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (startsWith(data, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return "application/pdf";
        }
        throw BusinessException.badRequest("FILE_TYPE_NOT_ALLOWED", "Only JPEG, PNG and PDF files are accepted");
    }

    /** Photo de profil : JPEG, PNG ou WebP uniquement, détecté par signature. */
    public static String detectImageType(byte[] data, long maxBytes) {
        if (data == null || data.length == 0) {
            throw BusinessException.badRequest("FILE_EMPTY", "Empty file");
        }
        if (data.length > maxBytes) {
            throw BusinessException.badRequest("PHOTO_TOO_LARGE", "Photo too large");
        }
        if (startsWith(data, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(data, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (data.length > 12 && startsWith(data, 0x52, 0x49, 0x46, 0x46)
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        throw BusinessException.badRequest("PHOTO_TYPE_NOT_ALLOWED", "Only JPEG, PNG and WebP images are accepted");
    }

    /** Pièce jointe de messagerie : photo (JPEG, PNG, WebP), PDF ou vidéo (MP4, MOV, WebM). Type lu dans les octets. */
    public static String detectAttachmentType(byte[] data) {
        if (data == null || data.length == 0) {
            throw BusinessException.badRequest("FILE_EMPTY", "Empty file");
        }
        if (startsWith(data, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return "application/pdf";
        }
        if (data.length > 12 && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p') {
            String brand = new String(data, 8, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (java.util.Set.of("heic", "heix", "hevc", "heim", "heis", "mif1", "msf1", "avif", "avis").contains(brand)) {
                throw BusinessException.badRequest("ATTACHMENT_TYPE_NOT_ALLOWED", "HEIC/AVIF images are not supported");
            }
            return brand.startsWith("qt") ? "video/quicktime" : "video/mp4";
        }
        if (startsWith(data, 0x1A, 0x45, 0xDF, 0xA3)) {
            return "video/webm";
        }
        try {
            return detectImageType(data, Long.MAX_VALUE);
        } catch (BusinessException e) {
            throw BusinessException.badRequest("ATTACHMENT_TYPE_NOT_ALLOWED", "Only photos, videos and PDF files are accepted");
        }
    }

    private static boolean startsWith(byte[] data, int... sig) {
        if (data.length < sig.length) {
            return false;
        }
        for (int i = 0; i < sig.length; i++) {
            if ((data[i] & 0xFF) != sig[i]) {
                return false;
            }
        }
        return true;
    }

    public static String safeFilename(String name) {
        if (name == null) {
            return null;
        }
        String cleaned = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.substring(0, Math.min(cleaned.length(), 200));
    }
}
