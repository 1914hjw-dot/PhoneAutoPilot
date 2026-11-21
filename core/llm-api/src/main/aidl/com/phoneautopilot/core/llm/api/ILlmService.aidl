package com.phoneautopilot.core.llm.api;

import com.phoneautopilot.core.llm.api.ILlmStreamCallback;

interface ILlmService {
    String getStateJson();
    void loadModel(String configJson);
    String generate(String requestJson);
    oneway void streamGenerate(String requestJson, ILlmStreamCallback callback);
    void unloadModel();
    String runBenchmark(String configJson);
}
