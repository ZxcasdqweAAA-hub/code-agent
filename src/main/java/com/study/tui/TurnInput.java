package com.study.tui;

public record TurnInput(String displayText, String promptText) {
    public TurnInput {
        displayText = displayText == null ? "" : displayText;
        promptText = promptText == null ? "" : promptText;
    }

    public static TurnInput plain(String text) {
        return new TurnInput(text, text);
    }

    public static TurnInput injected(String displayText, String promptText) {
        return new TurnInput(displayText, promptText);
    }
}
