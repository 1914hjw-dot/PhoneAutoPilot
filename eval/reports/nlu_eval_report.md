# NLU Golden Evaluation Report

- Total Cases: 315
- Intent Accuracy: 314/315 (99.68%, target >= 95%)
- Full Argument Accuracy: 314/315 (99.68%, target >= 90%)
- Kakao Extraction Accuracy: 90/90 (100.00%, target >= 95%)

## Sample Misses (1)
- [INTENT] 일정 취소해 -> Calls(calls=[ToolCall(id=c1, tool=calendar.delete_event, args={"target":{"keyword":"해"}}, dependsOn=[])])
