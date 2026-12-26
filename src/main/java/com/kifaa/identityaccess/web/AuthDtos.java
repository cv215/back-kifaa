package com.kifaa.identityaccess.web;

import com.kifaa.identityaccess.domain.User.AccountType;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Set;

public final class AuthDtos {

    private AuthDtos() {
    }

    /** Mot de passe : 10 caractères minimum, au moins une lettre et un chiffre. */
    public static final String PASSWORD_REGEX = "^(?=.*[A-Za-z])(?=.*\\d).{10,128}$";

    public record RegisterRequest(
            @NotNull AccountType accountType,
            @NotBlank @Size(max = 100) String firstName,
            @NotBlank @Size(max = 100) String lastName,
            @NotBlank @Pattern(regexp = "^\\+?[0-9]{8,15}$", message = "invalid phone") String phone,
            @NotBlank @Pattern(regexp = "^[A-Z]{2}$", message = "ISO country code expected") String country,
            /** Facultative à l'inscription (complétée ensuite dans le profil). */ @Size(max = 100) String city,
            @NotBlank @Email @Size(max = 190) String email,
            @NotBlank @Pattern(regexp = PASSWORD_REGEX, message = "weak password") String password,
            @Pattern(regexp = "^(fr|en)$") String preferredLanguage,
            @Size(max = 16) String referralCode,
            @Size(max = 200) String companyName,
            @NotBlank @Size(max = 100) String deviceId,
            @Size(max = 255) String deviceLabel,
            /** Case « J'accepte les CGU et la politique de confidentialité » (obligatoire). */
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.AssertTrue(message = "terms must be accepted") Boolean acceptTerms) {
    }

    /** restoreAccount : l'utilisateur confirme vouloir récupérer son compte en cours de suppression. */
    public record LoginRequest(@NotBlank @Size(max = 190) String identifier,
                               @NotBlank @Size(max = 128) String password,
                               @NotBlank @Size(max = 100) String deviceId,
                               @Size(max = 255) String deviceLabel,
                               Boolean restoreAccount) {
        public LoginRequest(String identifier, String password, String deviceId, String deviceLabel) {
            this(identifier, password, deviceId, deviceLabel, null);
        }
    }

    public record DeviceVerifyRequest(@NotBlank String identifier, @NotBlank @Size(max = 100) String deviceId,
                                      @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code,
                                      @Size(max = 255) String deviceLabel) {
    }

    public record RefreshRequest(@NotBlank String refreshToken) {
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Pattern(regexp = PASSWORD_REGEX, message = "weak password") String newPassword) {
    }

    /** Mot de passe oublié : l'identifiant est l'e-mail ou le téléphone du compte. */
    public record ForgotPasswordRequest(@NotBlank @Size(max = 190) String identifier) {
    }

    /** Canal déduit de la forme de l'identifiant (EMAIL ou SMS), identique que le compte existe ou non. */
    public record ForgotPasswordResponse(String channel) {
    }

    public record ResetPasswordRequest(@NotBlank @Size(max = 190) String identifier,
                                       @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code,
                                       @NotBlank @Pattern(regexp = PASSWORD_REGEX, message = "weak password") String newPassword) {
    }

    public record OtpVerifyRequest(@NotBlank @Pattern(regexp = "^(EMAIL|PHONE)$") String target,
                                   @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {
    }

    public record OtpSendRequest(@NotBlank @Pattern(regexp = "^(EMAIL|PHONE)$") String target) {
    }

    public record TokenResponse(String accessToken, String refreshToken, int expiresIn, boolean mustChangePassword,
                                UserSummary user) {
    }

    /** Réponse de connexion : soit des jetons, soit une demande de vérification du nouvel appareil. */
    public record LoginResponse(boolean deviceVerificationRequired, String verificationChannel, TokenResponse tokens) {
    }

    public record UserSummary(Long id, String userCode, String referralCode, String email, String phone,
                              String firstName, String lastName, String accountType, String activeMode,
                              boolean emailVerified, boolean phoneVerified, boolean pinSet, Set<String> roles,
                              Set<String> permissions, String preferredLanguage, String kycStatus,
                              String financialEnvironment, Long photoVersion, String city,
                              String companyName) {
    }
}
