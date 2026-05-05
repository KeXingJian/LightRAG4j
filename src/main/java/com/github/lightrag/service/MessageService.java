package com.github.lightrag.service;

import com.github.lightrag.model.Message;
import com.github.lightrag.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class MessageService {

    private final MessageRepository messageRepository;

    @Transactional
    public Message saveQuestion(String question, String mode) {
        Message msg = Message.builder()
                .question(question)
                .mode(mode)
                .status(Message.MsgStatus.PENDING)
                .build();
        return messageRepository.save(msg);
    }

    @Transactional
    public void saveAnswer(String id, String answer) {
        messageRepository.findById(id).ifPresent(msg -> {
            msg.setAnswer(answer);
            msg.setStatus(Message.MsgStatus.ANSWERED);
            messageRepository.save(msg);
            log.info("[kxj: 对话记录已保存 - id={}]", id);
        });
    }


    public List<Message> listAll() {
        return messageRepository.findAllByOrderByCreatedAtDesc();
    }
}
