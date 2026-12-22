package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.scim.SsfScimSubject;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifier;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.session.SsfSubjectClaimsMatcher;

/**
 * {@link SsfPrincipalNameResolver} for users whose principal name is their {@code sub},
 * the default of an OpenID Connect login. It takes the principal name from what a subject
 * says about the {@code sub} of its user:
 * <ul>
 * <li>the {@code sub} of an {@code iss_sub} identifier and the {@code id} of an
 * {@code opaque} one, which may as well name a session;</li>
 * <li>the attributes of a {@code scim} resource that are compared with the {@code sub}
 * claim, by default its {@code externalId} and its {@code id};</li>
 * <li>any of that in the identifiers of {@code aliases}.</li>
 * </ul>
 * A subject that names its user in another way, by an email address or a phone number,
 * and one that only names a session, has no principal name here.
 */
public class DefaultSsfPrincipalNameResolver implements SsfPrincipalNameResolver {

    private final Map<String, String> scimAttributeClaims;

    public DefaultSsfPrincipalNameResolver() {
        this(SsfSubjectClaimsMatcher.DEFAULT_SCIM_ATTRIBUTE_CLAIMS);
    }

    /**
     * @param scimAttributeClaims the attributes of a {@code scim} subject and the claim
     * each is compared with; those compared with {@code sub} are principal names
     */
    public DefaultSsfPrincipalNameResolver(Map<String, String> scimAttributeClaims) {
        SsfAssert.notNull(scimAttributeClaims, "scimAttributeClaims must not be null");
        this.scimAttributeClaims = Map.copyOf(scimAttributeClaims);
    }

    @Override
    public Collection<String> principalNames(SsfSubject subject) {
        Set<String> principalNames = new LinkedHashSet<>();
        SsfSubjectIdentifier user = subject.userIdentifier();
        if (user != null) {
            addPrincipalNames(user, principalNames);
        }
        else if (subject.session() == null && subject.opaqueId() != null) {
            // an opaque identifier does not tell whether it names a session or a user
            principalNames.add(subject.opaqueId());
        }
        return principalNames;
    }

    private void addPrincipalNames(SsfSubjectIdentifier user, Set<String> principalNames) {
        if (user.isIssSub() || user.isOpaque()) {
            if (user.value() != null) {
                principalNames.add(user.value());
            }
        }
        else if (user.isScim()) {
            SsfScimSubject resource = SsfScimSubject.from(user);
            this.scimAttributeClaims.forEach((attribute, claim) -> {
                if ("sub".equals(claim)) {
                    Object value = "id".equals(attribute) ? resource.id() : resource.claims().get(attribute);
                    if (value instanceof String name && !name.isBlank()) {
                        principalNames.add(name);
                    }
                }
            });
        }
        else {
            user.aliases().forEach((alias) -> addPrincipalNames(alias, principalNames));
        }
    }

}
