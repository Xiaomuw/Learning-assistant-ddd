package com.learningassistant.conversation.application;

public class ChatJobNotFoundException extends RuntimeException {
    public ChatJobNotFoundException(String jobId) {
        super("chat job not found: " + jobId);
    }
}
