package com.docpilot.ai;

/** A structured model answer with the usage of the call that produced it. */
public record AiResult<T>(T value, AiUsage usage) {
}
