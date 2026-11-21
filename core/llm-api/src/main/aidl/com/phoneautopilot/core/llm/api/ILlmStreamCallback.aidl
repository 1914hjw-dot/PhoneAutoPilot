package com.phoneautopilot.core.llm.api;

oneway interface ILlmStreamCallback {
    void onToken(String chunk);
    void onComplete(String responseJson);
    void onError(String message);
}
