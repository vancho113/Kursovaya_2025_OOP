package com.example.schedulebot.bot;

import com.example.schedulebot.service.ScheduleService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.KeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class TelegramBot extends TelegramLongPollingBot {

    private final ScheduleService scheduleService;
    private final Map<Long, String> userGroupMap = new ConcurrentHashMap<>();
    private final Map<Long, String> userDaySelectionMap = new ConcurrentHashMap<>();

    @Value("${telegram.bot.name}")
    private String botName;

    public TelegramBot(@Value("${telegram.bot.token}") String botToken,
                       ScheduleService scheduleService) {
        super(botToken);
        this.scheduleService = scheduleService;
        System.out.println("Бот инициализирован.");
    }

    @Override
    public String getBotUsername() {
        return botName;
    }

    @Override
    public void onUpdateReceived(Update update) {

        if (!update.hasMessage() || !update.getMessage().hasText()) return;

        String messageText = update.getMessage().getText().trim();
        Long chatId = update.getMessage().getChatId();

        // Если мы ждём от пользователя выбор дня
        if ("awaiting_day".equals(userDaySelectionMap.get(chatId))) {

            if (messageText.equals("⬅ Назад")) {
                userDaySelectionMap.remove(chatId);
                sendResponse(chatId, "Ок, возвращаемся в главное меню.");
                return;
            }

            String normalizedDay = scheduleService.normalizeDay(messageText);
            if (normalizedDay == null) {
                sendDayChoiceKeyboard(chatId); // попросим выбрать из списка
                return;
            }

            String group = userGroupMap.get(chatId);
            if (group == null) {
                userDaySelectionMap.remove(chatId);
                sendResponse(chatId, "Сначала введите номер группы через /start.");
                return;
            }

            int weekType = scheduleService.calculateWeekType(LocalDate.now());
            String answer = scheduleService.getResponseForDay(normalizedDay, weekType, group);

            userDaySelectionMap.remove(chatId);  // выходим из режима выбора дня
            sendResponse(chatId, answer);
            return;
        }

        try {
            if (messageText.equals("/start")) {
                userGroupMap.remove(chatId);
                sendResponse(chatId, "👋 Привет, я бот для расписания \"ЛЭТИ\"! Введите номер вашей группы (4 цифры):");
                return;
            }
            if (messageText.equals("Сбросить группу")) {
                userGroupMap.remove(chatId);
                sendResponse(chatId, "Группа сброшена. Введите новую (например: 4351):");
                return;
            }
            if (!userGroupMap.containsKey(chatId)) {
                if (messageText.matches("\\d{4}")) { // проверка на 4-х значное число
                    String groupNumber = messageText;
                    boolean exists = scheduleService.groupExists(groupNumber);
                    if (!exists) { // обработка случаев при вводе группы
                        sendResponse(chatId, "❌ Группа " + groupNumber + " не найдена в базе университета.\n" +
                                "Проверьте номер и попробуйте снова (например: 4351).");
                    } else {
                        userGroupMap.put(chatId, groupNumber);
                        sendResponse(chatId, "✅ Группа " + groupNumber + " сохранена! Выберите действие в меню.");
                    }

                } else {
                    sendResponse(chatId, "❌ Введите 4 цифры номера группы (например 4351):");
                }
                return;
            }

            String group = userGroupMap.get(chatId);
            String response = "";

            switch (messageText) {
                case "📅 На сегодня":
                    response = scheduleService.getResponseForNearLesson(group);
                    break;
                case "👉 На завтра":
                    response = scheduleService.getResponseForTomorrow(group);
                    break;
                case "➡ Следующая неделя":
                    int currentWeek = scheduleService.calculateWeekType(LocalDate.now());
                    int nextWeek = (currentWeek == 1) ? 2 : 1;
                    response = scheduleService.getResponseForWholeWeek(nextWeek, group);
                    break;
                case "📆 Текущая неделя":
                    int curWeek = scheduleService.calculateWeekType(LocalDate.now());
                    response = scheduleService.getResponseForWholeWeek(curWeek, group);
                    break;
                case "📖 Выбрать день":
                    // запоминаем, что от этого пользователя ждём название дня
                    userDaySelectionMap.put(chatId, "awaiting_day");
                    sendDayChoiceKeyboard(chatId);
                    return; // дальше ничего не делаем
                default:
                    handleCommand(chatId, messageText);
                    return;
            }
            sendResponse(chatId, response); // отправляем в клавиатуру
        } catch (Exception e) {
            e.printStackTrace();
            sendResponse(chatId, "⚠️ Произошла ошибка: " + e.getMessage());
        }
    }
    private void sendDayChoiceKeyboard(Long chatId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите день недели:");

        ReplyKeyboardMarkup keyboardMarkup = new ReplyKeyboardMarkup();
        List<KeyboardRow> keyboard = new ArrayList<>();

        KeyboardRow row1 = new KeyboardRow();
        row1.add("Понедельник");
        row1.add("Вторник");

        KeyboardRow row2 = new KeyboardRow();
        row2.add("Среда");
        row2.add("Четверг");

        KeyboardRow row3 = new KeyboardRow();
        row3.add("Пятница");
        row3.add("Суббота");

        KeyboardRow row4 = new KeyboardRow();
        row4.add("Воскресенье");
        row4.add("⬅ Назад");

        keyboard.add(row1);
        keyboard.add(row2);
        keyboard.add(row3);
        keyboard.add(row4);

        keyboardMarkup.setKeyboard(keyboard);
        keyboardMarkup.setResizeKeyboard(true);

        message.setReplyMarkup(keyboardMarkup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

    private void handleCommand(Long chatId, String text) {  // Обработка произвольного текста
        sendResponse(chatId, "Используйте кнопки меню 👇");
    }

    private void sendResponse(Long chatId, String text) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(text);

        ReplyKeyboardMarkup keyboardMarkup = new ReplyKeyboardMarkup();
        List<KeyboardRow> keyboard = new ArrayList<>();
        KeyboardRow row1 = new KeyboardRow();
        row1.add("📅 На сегодня");
        row1.add("👉 На завтра");
        KeyboardRow row2 = new KeyboardRow();
        row2.add("📆 Текущая неделя");
        row2.add("➡ Следующая неделя");
        KeyboardRow row3 = new KeyboardRow();
        row3.add("📖 Выбрать день");
        row3.add("Сбросить группу");

        keyboard.add(row1);
        keyboard.add(row2);
        keyboard.add(row3);

        keyboardMarkup.setKeyboard(keyboard);
        keyboardMarkup.setResizeKeyboard(true);
        message.setReplyMarkup(keyboardMarkup);
        try {
            execute(message);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

}
