package com.phoneautopilot.core.llm.api;

import com.phoneautopilot.core.llm.api.ILlmStreamCallback;

interface ILlmService {
    String getStateJson();
    void loadModel(String configJson);

    /**
     * 비동기 생성 요청. 요청 즉시 반환되며 결과는 [callback]으로 온다 (ADR-009).
     * 요청 취소는 [cancelGenerate]로 한다.
     */
    oneway void generateAsync(String requestJson, ILlmStreamCallback callback);

    /**
     * 진행 중인 생성 요청을 취소하고 네이티브 추론을 중단한다 (ADR-009).
     */
    oneway void cancelGenerate(String requestId);

    void unloadModel();
    String runBenchmark(String configJson);
}
