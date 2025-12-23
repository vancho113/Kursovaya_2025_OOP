package com.example.schedulebot.service;

import com.fasterxml.jackson.databind.JsonNode;      // Узел JSON-дерева: позволяет обращаться к полям по имени
import com.fasterxml.jackson.databind.ObjectMapper; // Класс для парсинга JSON-строки в JsonNode
import org.springframework.stereotype.Service;      // Аннотация, помечающая класс как сервис для Spring
import org.springframework.web.client.RestTemplate; // HTTP‑клиент для отправки запросов (GET/POST)

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;               // Умеет считать разницу в днях/неделях и т.п.
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

@Service // Класс автоматически создаётся Spring и может внедряться в другие компоненты как зависимость
public class ScheduleService {

    // Один экземпляр HTTP‑клиента для всех запросов к API
    private final RestTemplate restTemplate = new RestTemplate();

    // Один экземпляр парсера JSON
    private final ObjectMapper objectMapper = new ObjectMapper();

    // Базовый URL API расписания ЛЭТИ; дальше добавляем параметры (?groupNumber=XXXX)
    private final String API_BASE_URL = "https://digital.etu.ru/api/mobile/schedule";

    // Проверка существования группы в API
    public boolean groupExists(String groupNumber) {
        // Формируем полный URL с номером группы
        String url = API_BASE_URL + "?groupNumber=" + groupNumber;
        try {

            String jsonResponse = restTemplate.getForObject(url, String.class);
            // Если ответа нет или он пустой – считаем, что группа не найдена
            if (jsonResponse == null || jsonResponse.isEmpty()) {
                return false;
            }
            // Парсим строку в JSON‑дерево
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode groupNode = root.path(groupNumber);

            return !groupNode.isMissingNode() && !groupNode.isNull();
        } catch (Exception e) {
            e.printStackTrace();
            // При любой ошибке (сеть, формат JSON и т.п.) безопасно сказать, что группы нет
            return false;
        }
    }

    // Точка отсчета: 1 сентября 2025 года — первая (нечётная) учебная неделя
    private static final LocalDate SEMESTER_START = LocalDate.of(2025, 9, 1);

    public int calculateWeekType(LocalDate date) {
        long weeksBetween = ChronoUnit.WEEKS.between(SEMESTER_START, date);
        return (weeksBetween % 2 == 0) ? 1 : 2;
    }

    public String getResponseForNearLesson(String group) {
        LocalDate today = LocalDate.now();
        String dayName = getRussianDayName(today.getDayOfWeek());
        int weekType = calculateWeekType(today);
        String schedule = fetchSchedule(group, dayName, weekType);  // Запрашиваем расписание на сегодня у API
        if (schedule.contains("В этот день занятий нет")) {
            return " На сегодня занятий больше нет. Отдыхайте 😴😴";
        }
        return "📅 Расписание на сегодня (" + dayName + "):\n " + schedule;
    }
    public String getResponseForTomorrow(String group) {
        LocalDate targetDate = LocalDate.now().plusDays(1);

        if (targetDate.getDayOfWeek() == DayOfWeek.SUNDAY) { // Если завтра воскресенье, сдвигаем на понедельник
            targetDate = targetDate.plusDays(1);
        }
        int weekType = calculateWeekType(targetDate); // Определяем тип недели для этой даты
        String dayName = getRussianDayName(targetDate.getDayOfWeek());
        return String.format("👉 Расписание на %s (%s неделя):\n%s",
                dayName, (weekType == 1 ? "нечетная" : "четная"),
                fetchSchedule(group, dayName, weekType));
    }
    public String getResponseForWholeWeek(int weekType, String group) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("РАСПИСАНИЕ НА НЕДЕЛЮ (%s):\n",
                (weekType == 1 ? "нечетная" : "четная")));
        String[] days = {"понедельник", "вторник", "среда", "четверг", "пятница", "суббота"};
        boolean hasLessons = false;
        for (String day : days) {
            String dailySchedule = fetchSchedule(group, day, weekType);
            if (!dailySchedule.contains("В этот день занятий нет")) {
                sb.append("\n \uD83D\uDFE5 ").append(day.toUpperCase()).append(":\n")
                        .append(dailySchedule).append("\n");
                hasLessons = true;
            }
        }
        if (!hasLessons) return "На этой неделе вообще нет пар! 🎉";
        return sb.toString();
    }

    private String fetchSchedule(String group, String dayName, int weekType) {
        String url = API_BASE_URL + "?groupNumber=" + group;
        try {
            String jsonResponse = restTemplate.getForObject(url, String.class);
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode groupNode = root.path(group); // В корне JSON должен быть объект с ключом = номер группы
            if (groupNode.isMissingNode()) {
                return "⚠️ Группа " + group + " не найдена.";
            }
            String dayIndex = String.valueOf(getDayIndex(dayName));
            JsonNode dayNode = groupNode.path("days").path(dayIndex);
            JsonNode lessonsNode = dayNode.path("lessons");
            if (dayNode.isMissingNode() || lessonsNode.isMissingNode()
                    || !lessonsNode.isArray() || lessonsNode.isEmpty()) {
                return "В этот день занятий нет 🎉";
            }

            List<Lesson> dayLessons = new ArrayList<>();
            for (JsonNode lessonNode : lessonsNode) {       // Проходим по массиву lessons и отбираем пары нужной недели
                String lessonWeek = lessonNode.path("week").asText();
                boolean isEveryWeek = lessonWeek.equals("0")
                        || lessonWeek.equals("null")
                        || lessonWeek.isEmpty();
                boolean isTargetWeek = lessonWeek.equals(String.valueOf(weekType));
                if (isEveryWeek || isTargetWeek) {
                    dayLessons.add(parseLesson(lessonNode));
                }
            }
            if (dayLessons.isEmpty()) {
                return "В этот день занятий нет (для данной недели) 🎉";
            }
            Collections.sort(dayLessons, Comparator.comparing(Lesson::getStartTime)); // Сортируем пары по времени начала (startTime)
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < dayLessons.size(); i++) {
                sb.append(dayLessons.get(i).toFormattedString(i + 1)).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            e.printStackTrace();
            return "⚠️ Ошибка связи с сервером.";
        }
    }
    private Lesson parseLesson(JsonNode node) {
        return new Lesson(
                node.path("name").asText("Предмет"),
                node.path("teacher").asText("Преподаватель"),
                node.path("room").asText("?"),                // Аудитория или "?"
                node.path("start_time").asText("??:??"),      // Время начала или "??:??", если данных нет
                node.path("end_time").asText("??:??"),        // Время конца или "??:??"
                node.path("subjectType").asText("Пара")
        );
    }
    public String getResponseForDay(String dayName, int weekType, String group) {
        return String.format("📅 Расписание на %s (%s неделя), гр. %s:\n%s",
                dayName,
                (weekType == 1 ? "нечетная" : "четная"),
                group,
                fetchSchedule(group, dayName, weekType));
    }

    public String normalizeDay(String input) {
        input = input.toLowerCase();
        if (input.startsWith("пон") || input.contains("mon")) return "понедельник";
        if (input.startsWith("вто") || input.contains("tue")) return "вторник";
        if (input.startsWith("сре") || input.contains("wed")) return "среда";
        if (input.startsWith("чет") || input.contains("thu")) return "четверг";
        if (input.startsWith("пят") || input.contains("fri")) return "пятница";
        if (input.startsWith("суб") || input.contains("sat")) return "суббота";
        if (input.startsWith("вос") || input.contains("sun")) return "воскресенье";
        return null;
    }

    private int getDayIndex(String dayName) {
        switch (dayName.toLowerCase()) {
            case "понедельник": return 0;
            case "вторник":     return 1;
            case "среда":       return 2;
            case "четверг":     return 3;
            case "пятница":     return 4;
            case "суббота":     return 5;
            default:            return 6; // воскресенье
        }
    }

    public String getRussianDayName(DayOfWeek day) {
        switch (day) {
            case MONDAY:    return "понедельник";
            case TUESDAY:   return "вторник";
            case WEDNESDAY: return "среда";
            case THURSDAY:  return "четверг";
            case FRIDAY:    return "пятница";
            case SATURDAY:  return "суббота";
            default:        return "воскресенье";
        }
    }


    private static class Lesson {
        String name;
        String teacher;
        String room;
        String startTime;
        String endTime;
        String type;

        public Lesson(String name, String teacher, String room,
                      String startTime, String endTime, String type) {
            this.name = name;
            this.teacher = teacher;
            this.room = room;
            this.startTime = startTime;
            this.endTime = endTime;
            this.type = type;
        }

        public String getStartTime() { return startTime; }
        public String toFormattedString(int index) {
            return String.format(
                    "%d. 🕒 %s - %s\n   📝 %s (%s)\n   👨‍🏫 %s\n   🚩 %s\n",
                    index, startTime, endTime, name, type, teacher, room
            );
        }
    }
}
