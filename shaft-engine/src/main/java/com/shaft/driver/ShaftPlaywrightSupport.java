package com.shaft.driver;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.shaft.gui.playwright.internal.PlaywrightSession;
import com.shaft.gui.playwright.internal.PlaywrightSessionFactory;
import com.shaft.gui.playwright.internal.PlaywrightSessionManager;

/**
 * Package-private Playwright session lifecycle helper backing {@link SHAFT.GUI.Playwright}.
 */
final class ShaftPlaywrightSupport {
    private ShaftPlaywrightSupport() {
    }

    static PlaywrightSession create() {
        return PlaywrightSessionFactory.create();
    }

    static PlaywrightSession attach(Page page) {
        return PlaywrightSessionFactory.attach(null, page.context().browser(), page.context(), page);
    }

    static PlaywrightSession attach(Playwright playwright, Browser browser, BrowserContext browserContext, Page page) {
        return PlaywrightSessionFactory.attach(playwright, browser, browserContext, page);
    }

    static void quit(PlaywrightSession session) {
        if (session == null) {
            return;
        }
        if (PlaywrightSessionManager.currentSession() == session) {
            PlaywrightSessionManager.clearSession();
        } else {
            session.close();
        }
    }
}
