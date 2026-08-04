/*
 * ETERNAL EMPIRES SOURCE-AVAILABLE LICENSE v1.0
 *
 * Copyright (c) 2026 Jonas Schnell, holder of the "Eternal Empires" trademark.
 * All rights reserved.
 *
 * "Software" means the code, assets, and documentation in this repository.
 * "Contribution" means anything You submit to this or a related Eternal
 * Empires repository. "Official Project" means the Eternal Empires
 * Minecraft server and anything it or its trademark holder officially
 * operates or authorizes in writing.
 *
 * You may view, use, copy, and modify the Software only for private,
 * non-commercial purposes on closed test/development systems not accessible
 * to the public. Any other use, including public servers, commercial use,
 * paid or ad-monetized services, or running a Minecraft server other than
 * the Official Project, is not permitted. Commercial use is reserved
 * exclusively for the Official Project.
 *
 * By submitting a Contribution, You grant the trademark holder an exclusive,
 * worldwide, perpetual, irrevocable, transferable, and sub-licensable right
 * to use, modify, distribute, and commercially exploit the Contribution, to
 * the fullest extent permitted by law, and confirm You hold the rights to
 * grant this. The Contribution becomes part of the Software and is governed
 * by these same terms; no part of the Software may be used, extracted, or
 * licensed on different terms merely because it originates from a
 * Contribution rather than from the trademark holder.
 *
 * "Eternal Empires" and its branding remain the trademark holder's property;
 * this license grants no right to use them beyond describing the Software's
 * origin.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND. TO THE
 * MAXIMUM EXTENT PERMITTED BY LAW, THE TRADEMARK HOLDER AND CONTRIBUTORS
 * ARE NOT LIABLE FOR DAMAGES ARISING FROM THE SOFTWARE, EXCEPT WHERE CAUSED
 * BY INTENT, GROSS NEGLIGENCE, OR RESULTING IN PERSONAL INJURY.
 *
 * This license terminates automatically upon breach; You must then stop
 * using the Software and destroy all copies. Governed by German law,
 * excluding conflict-of-law rules.
 */

package net.eternalempires.consent.paper.acceptance;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import net.eternalempires.consent.api.acceptance.ConsentAcceptanceProvider;
import net.eternalempires.consent.api.acceptance.ConsentAcceptanceState;
import net.eternalempires.consent.api.consent.ConsentVersionProvider;
import net.eternalempires.consent.common.model.ConsentPlayerModel;
import net.eternalempires.consent.common.model.ConsentVersionModel;
import dev.morphia.Datastore;
import dev.morphia.query.filters.Filters;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

@Slf4j
@Singleton
public class ConsentAcceptanceProviderImpl extends ConsentAcceptanceProvider {

    private static final int MAX_ATTEMPTS = 3;

    private static final long RETRY_BACKOFF_MILLIS = 250L;

    private final Datastore datastore;

    private final ConsentVersionProvider consentVersionProvider;

    @Inject
    public ConsentAcceptanceProviderImpl(Datastore datastore, ConsentVersionProvider versionProvider) {
        this.datastore = datastore;
        this.consentVersionProvider = versionProvider;

        ConsentAcceptanceProvider.setInstance(this);
    }

    @Override
    public @NotNull ConsentAcceptanceState getAcceptanceState(@NotNull UUID uuid) {
        final ConsentPlayerModel model = datastore.find(ConsentPlayerModel.class)
                .filter(Filters.eq("_id", uuid))
                .first();

        if (model == null) {
            return ConsentAcceptanceState.UNKNOWN;
        }

        final ConsentVersionModel storedVersion = model.getConsentVersion();

        if (storedVersion == null || storedVersion.getConsentVersion() == null) {
            return ConsentAcceptanceState.ACCEPTED_OUTDATED;
        }

        if (storedVersion.getConsentVersion().toHexString().equals(consentVersionProvider.getConsentVersion())) {
            return ConsentAcceptanceState.ACCEPTED;
        }

        return ConsentAcceptanceState.ACCEPTED_OUTDATED;
    }

    @Override
    public void accept(@NotNull UUID uuid, int clientVersion, @NotNull String clientLanguage) {
        final ObjectId versionId = new ObjectId(consentVersionProvider.getConsentVersion());

        final ConsentPlayerModel model = ConsentPlayerModel.builder()
                .uuid(uuid)
                .timestamp(System.currentTimeMillis())
                .consentVersion(ConsentVersionModel.builder().consentVersion(versionId).build())
                .clientVersion(clientVersion)
                .clientLanguage(clientLanguage)
                .build();

        RuntimeException lastError = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                datastore.save(model);

                if (attempt > 1) {
                    log.info("Persisted consent for {} on attempt {}", uuid, attempt);
                }

                return;
            } catch (RuntimeException e) {
                lastError = e;

                log.warn("Consent save attempt {} of {} failed for {}: {}", attempt, MAX_ATTEMPTS, uuid, e.toString());

                if (attempt < MAX_ATTEMPTS) {
                    sleepQuietly(RETRY_BACKOFF_MILLIS * attempt);
                }
            }
        }

        throw new IllegalStateException("Failed to persist consent for " + uuid + " after " + MAX_ATTEMPTS + " attempts", lastError);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
