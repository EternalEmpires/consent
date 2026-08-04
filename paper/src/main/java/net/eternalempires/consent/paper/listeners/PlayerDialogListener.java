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

package net.eternalempires.consent.paper.listeners;

import com.destroystokyo.paper.ClientOption;
import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import net.eternalempires.consent.api.acceptance.ConsentAcceptanceProvider;
import net.eternalempires.consent.api.acceptance.ConsentAcceptanceState;
import net.eternalempires.multilanguage.api.language.Language;
import net.eternalempires.multilanguage.api.language.LanguageProvider;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import lombok.AllArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Singleton
@AllArgsConstructor(onConstructor_ = @Inject)
public class PlayerDialogListener implements Listener {

    private static final Key AGREE_KEY = Key.key("consent:agreement/agree");

    private static final Key DISAGREE_KEY = Key.key("consent:agreement/disagree");

    private static final long DIALOG_TIMEOUT_MINUTES = 2L;

    private static final int PERSIST_THREADS = 8;

    private final ConsentAcceptanceProvider consentAcceptanceProvider;

    private final ConcurrentHashMap<UUID, PendingConsent> pending = new ConcurrentHashMap<>();

    private final Executor persistExecutor = Executors.newFixedThreadPool(PERSIST_THREADS, r -> {
        final Thread thread = new Thread(r, "consent-persist-" + persistThreadCounter.getAndIncrement());

        thread.setDaemon(true);

        return thread;
    });

    private static final AtomicInteger persistThreadCounter = new AtomicInteger();

    @EventHandler
    public void onPlayerConfigure(@NotNull AsyncPlayerConnectionConfigureEvent event) {
        final PlayerConfigurationConnection connection = event.getConnection();

        final UUID uniqueId = resolveUniqueId(connection);

        final Language language = resolveLanguage(connection);

        if (uniqueId == null) {
            connection.disconnect(language.getTranslation("consent.dialog.invalid-connection").asComponent());

            return;
        }

        final ConsentAcceptanceState state;

        try {
            state = consentAcceptanceProvider.getAcceptanceState(uniqueId);
        } catch (RuntimeException e) {
            log.error("Failed to read consent state for {}", uniqueId, e);

            connection.disconnect(errorComponent());

            return;
        }

        if (state == ConsentAcceptanceState.ACCEPTED) {
            return;
        }

        final Dialog dialog = state == ConsentAcceptanceState.ACCEPTED_OUTDATED
                ? buildOutdatedDialog(language)
                : buildInitialDialog(language);

        final String clientLanguage = language.getBcp47Code();

        final CompletableFuture<Boolean> response = new CompletableFuture<>();

        final PendingConsent newPending = new PendingConsent(response, clientLanguage);

        final PendingConsent previous = pending.put(uniqueId, newPending);

        if (previous != null) {
            previous.future.complete(false);
        }

        final Audience audience = connection.getAudience();

        try {
            audience.showDialog(dialog);

            final boolean accepted;

            try {
                accepted = response.get(DIALOG_TIMEOUT_MINUTES, TimeUnit.MINUTES);
            } catch (TimeoutException e) {
                log.info("Consent dialog timed out for {}", uniqueId);

                connection.disconnect(language.getTranslation("consent.dialog.rejected.body").asComponent());

                return;
            } catch (ExecutionException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }

                log.warn("Consent dialog wait interrupted for {}: {}", uniqueId, e.toString());

                connection.disconnect(errorComponent());

                return;
            }

            if (!accepted) {
                audience.closeDialog();

                connection.disconnect(language.getTranslation("consent.dialog.rejected.body").asComponent());
            }
        } catch (RuntimeException e) {
            log.error("Failed to process consent dialog for {}", uniqueId, e);

            try {
                connection.disconnect(errorComponent());
            } catch (RuntimeException ignored) {
            }
        } finally {
            pending.remove(uniqueId, newPending);
        }
    }

    @EventHandler
    public void onDialogResponse(@NotNull PlayerCustomClickEvent event) {
        if (!(event.getCommonConnection() instanceof PlayerConfigurationConnection configurationConnection)) {
            return;
        }

        final UUID uuid = configurationConnection.getProfile().getId();

        if (uuid == null) {
            return;
        }

        final PendingConsent pendingConsent = pending.get(uuid);

        if (pendingConsent == null) {
            return;
        }

        final Key key = event.getIdentifier();

        if (DISAGREE_KEY.equals(key)) {
            pendingConsent.future.complete(false);

            return;
        }

        if (!AGREE_KEY.equals(key)) {
            return;
        }

        if (!pendingConsent.persisting.compareAndSet(false, true)) {
            return;
        }

        persistExecutor.execute(() -> {
            try {
                consentAcceptanceProvider.accept(uuid, 0, pendingConsent.clientLanguage);

                pendingConsent.future.complete(true);
            } catch (Throwable t) {
                log.error("Failed to persist consent for {}", uuid, t);

                pendingConsent.future.completeExceptionally(t);
            }
        });
    }

    @EventHandler
    public void onConnectionClose(@NotNull PlayerConnectionCloseEvent event) {
        final PendingConsent pendingConsent = pending.remove(event.getPlayerUniqueId());

        if (pendingConsent != null) {
            pendingConsent.future.complete(false);
        }
    }

    private static UUID resolveUniqueId(PlayerConfigurationConnection connection) {
        try {
            return connection.getProfile().getId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Language resolveLanguage(PlayerConfigurationConnection connection) {
        String languageTag;

        try {
            final String[] parts = connection.getClientOption(ClientOption.LOCALE).split("_");

            languageTag = parts[0] + "-" + parts[1].toUpperCase();
        } catch (Exception e) {
            languageTag = LanguageProvider.getInstance().getDefaultLanguage().getBcp47Code();
        }

        return Objects.requireNonNullElse(
                LanguageProvider.getInstance().getLanguage(languageTag),
                LanguageProvider.getInstance().getDefaultLanguage()
        );
    }

    private static Dialog buildInitialDialog(Language language) {
        return Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(language.getTranslation("consent.dialog.title").asComponent())
                        .canCloseWithEscape(false)
                        .body(List.of(DialogBody.plainMessage(language.getTranslation("consent.dialog.body").asComponent())))
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.create(
                                language.getTranslation("consent.dialog.button.accept.label").asComponent(),
                                language.getTranslation("consent.dialog.button.accept.hint").asComponent(),
                                100,
                                DialogAction.customClick(AGREE_KEY, null)
                        ),
                        ActionButton.create(
                                language.getTranslation("consent.dialog.button.reject.label").asComponent(),
                                language.getTranslation("consent.dialog.button.reject.hint").asComponent(),
                                100,
                                DialogAction.customClick(DISAGREE_KEY, null)
                        )
                )));
    }

    private static Dialog buildOutdatedDialog(Language language) {
        return Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(language.getTranslation("consent.dialog.outdated.title").asComponent())
                        .canCloseWithEscape(false)
                        .body(List.of(DialogBody.plainMessage(language.getTranslation("consent.dialog.outdated.body").asComponent())))
                        .build())
                .type(DialogType.confirmation(
                        ActionButton.create(
                                language.getTranslation("consent.dialog.outdated.button.accept.label").asComponent(),
                                language.getTranslation("consent.dialog.outdated.button.accept.hint").asComponent(),
                                100,
                                DialogAction.customClick(AGREE_KEY, null)
                        ),
                        ActionButton.create(
                                language.getTranslation("consent.dialog.outdated.button.reject.label").asComponent(),
                                language.getTranslation("consent.dialog.outdated.button.reject.hint").asComponent(),
                                100,
                                DialogAction.customClick(DISAGREE_KEY, null)
                        )
                )));
    }

    private static Component errorComponent() {
        return Component.text(
                "An error occurred while processing the consent dialog. Please try again later.",
                NamedTextColor.RED
        );
    }

    @RequiredArgsConstructor
    private static final class PendingConsent {

        private final CompletableFuture<Boolean> future;

        private final String clientLanguage;

        private final java.util.concurrent.atomic.AtomicBoolean persisting = new java.util.concurrent.atomic.AtomicBoolean(false);
    }
}
