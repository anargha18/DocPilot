package com.docpilot.ai.analysis;

/** Allowed categories; the JSON schema sent to the model lists them, so the model cannot invent new ones. */
public enum DocumentCategory {
    REPORT, ANNOUNCEMENT, POLICY, MEMO, FINANCIAL, MARKETING, TECHNICAL, OTHER
}
