package com.orderpilot.agent.chat;

import org.springframework.ai.document.Document;

import com.orderpilot.agent.chat.ChatDtos.Source;

/** Turns a retrieved chunk into a citation for the UI. */
public final class Sources {

    private Sources() {
    }

    public static Source of(Document d) {
        var meta = d.getMetadata();
        Object page = meta.get("page_number");
        String text = d.getText() == null ? "" : d.getText().strip();
        return new Source(
                String.valueOf(meta.getOrDefault("documentId", "")),
                String.valueOf(meta.getOrDefault("fileName", "")),
                page instanceof Number n ? n.intValue() : null,
                d.getScore(),
                text.length() > 220 ? text.substring(0, 220) + "…" : text);
    }
}
