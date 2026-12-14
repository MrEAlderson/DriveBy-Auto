package com.android.car.libraries.apphost.external.model.widgets;

import androidx.annotation.Nullable;
import androidx.car.app.annotations.CarProtocol;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarText;
import androidx.car.app.model.Template;
import java.util.Collections;
import java.util.List;

/**
 * A screen of Android Auto's own host library that Gemini's car screens send (asking to connect
 * an app, for one). Named and laid out as there, so that the Car App Library's Bundler can read
 * it: a heading, a text and buttons. Shown as a [androidx.car.app.model.MessageTemplate].
 */
@CarProtocol
@SuppressWarnings({"unused", "RestrictedApi"})
public final class PaneWidget implements Template {
    @Nullable private final CarText headerText;
    @Nullable private final CarText paneText;
    @Nullable private final List<Action> actions;

    private PaneWidget() {
        headerText = null;
        paneText = null;
        actions = null;
    }

    @Nullable public CarText getHeaderText() { return headerText; }
    @Nullable public CarText getPaneText() { return paneText; }
    public List<Action> getActions() { return actions == null ? Collections.emptyList() : actions; }
}
