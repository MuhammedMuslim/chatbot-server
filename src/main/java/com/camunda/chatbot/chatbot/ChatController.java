package com.camunda.chatbot.chatbot;

import io.camunda.zeebe.client.ZeebeClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/chat")
@CrossOrigin(origins = "*")
public class ChatController {

    private static final Logger LOG = LoggerFactory.getLogger(ChatController.class);
    private final ZeebeClient zeebeClient;
    private final ChatService chatService;

    @Value("${camunda.bpmn.process-id:Process_xadodio_chat-final}")
    private String bpmnProcessId;

    public ChatController(ZeebeClient zeebeClient, ChatService chatService) {
        this.zeebeClient = zeebeClient;
        this.chatService = chatService;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("ok", true, "bpmnProcessId", bpmnProcessId, "feedbackJobType", "User_Feedback");
    }

    public static class StartChatRequest {
        public String studentEmail;
        public String initialMessage;
    }

    @PostMapping("/start")
    public ResponseEntity<?> startChat(@RequestBody StartChatRequest request) {
        String email = request != null && request.studentEmail != null ? request.studentEmail.trim() : "";
        String text = request != null && request.initialMessage != null ? request.initialMessage.trim() : "";

        Map<String, Object> variables = new HashMap<>();
        variables.put("absenceRequest", text);
        if (!email.isEmpty()) {
            variables.put("studentEmail", email);
        }
        variables.put(
                "currentEmail",
                Map.of("plainTextBody", text, "attachments", List.of()));

        LOG.info("Creating process {} with absenceRequest length {}", bpmnProcessId, text.length());

        var event = zeebeClient
                .newCreateInstanceCommand()
                .bpmnProcessId(bpmnProcessId)
                .latestVersion()
                .variables(variables)
                .send()
                .join();

        long conversationId = event.getProcessInstanceKey();
        return ResponseEntity.ok(Map.of("conversationId", conversationId));
    }

    @GetMapping("/{conversationId}")
    public ResponseEntity<?> getLatestMessage(@PathVariable long conversationId) {
        String responseText = chatService.getLatestResponse(conversationId);
        Long pendingJobKey = chatService.getPendingJobKey(conversationId);

        if (responseText == null || responseText.isBlank()) {
            return ResponseEntity.ok(Map.of("status", "waiting"));
        }

        if (pendingJobKey != null) {
            return ResponseEntity.ok(Map.of("status", "pending_user_reply", "message", responseText));
        }

        return ResponseEntity.ok(Map.of("status", "processing", "message", responseText));
    }

    public static class ReplyRequest {
        public String message;
    }

    @PostMapping("/{conversationId}")
    public ResponseEntity<?> replyToChat(@PathVariable long conversationId, @RequestBody ReplyRequest request) {
        String message = request != null && request.message != null ? request.message.trim() : "";
        if (message.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "message must not be empty"));
        }

        Long jobKey = chatService.getPendingJobKey(conversationId);
        if (jobKey == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "No pending chat request found for this conversation"));
        }

        LOG.info("Completing job {} for process {} (reply length {})", jobKey, conversationId, message.length());

        zeebeClient.newCompleteCommand(jobKey).variables(Map.of("absenceRequest", message)).send().join();

        chatService.clearPendingJob(conversationId);

        return ResponseEntity.ok(Map.of("status", "sent"));
    }
}
