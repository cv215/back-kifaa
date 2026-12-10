package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.Permission;
import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.web.AuthDtos.UserSummary;
import com.kifaa.shared.config.AppEnvironment;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class UserSummaryAssembler {

    private final UserProfileRepository profiles;
    private final KycStatusPort kyc;
    private final AppEnvironment env;

    public UserSummaryAssembler(UserProfileRepository profiles, KycStatusPort kyc, AppEnvironment env) {
        this.profiles = profiles;
        this.kyc = kyc;
        this.env = env;
    }

    public static Set<String> roleCodes(User u) {
        return u.getRoles().stream().map(Role::getCode).collect(Collectors.toSet());
    }

    public static Set<String> permissionCodes(User u) {
        return u.getRoles().stream().flatMap(r -> r.getPermissions().stream()).map(Permission::getCode)
                .collect(Collectors.toSet());
    }

    public UserSummary toSummary(User u) {
        UserProfile p = profiles.findByUserId(u.getId()).orElse(null);
        return new UserSummary(u.getId(), u.getUserCode(), u.getReferralCode(), u.getEmail(), u.getPhone(),
                p == null ? null : p.getFirstName(), p == null ? null : p.getLastName(),
                u.getAccountType().name(), u.getActiveMode() == null ? null : u.getActiveMode().name(),
                u.isEmailVerified(), u.isPhoneVerified(), u.getPinHash() != null,
                roleCodes(u), permissionCodes(u), p == null ? "fr" : p.getPreferredLanguage(),
                kyc.latestStatus(u.getId()), env.financial(),
                p == null ? null : p.photoVersion(), p == null ? null : p.getCity(),
                u.getAccountType() == User.AccountType.BUSINESS ? kyc.companyName(u.getId()) : null);
    }
}
