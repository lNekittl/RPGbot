package RPGbot;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Proxy.Type;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.util.LongPollingSingleThreadUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.forum.CreateForumTopic;
import org.telegram.telegrambots.meta.api.methods.forum.EditForumTopic;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendMessageDraft;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.forum.ForumTopic;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboardRemove;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

public class RPGbot implements LongPollingSingleThreadUpdateConsumer {
    private static final String OPENROUTER_API_KEY = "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";
    private static final String MODEL = "nvidia/nemotron-3-super-120b-a12b:free,arcee-ai/trinity-large-preview:free";
    private static final String BOT_TOKEN = "8683264536:AAEFZ7M2uI2-S4RrnXc_kXYTtN__mD93uFA";
    private static final String SYSTEM_PROMPT = "Ты — мастер интерактивной RPG-истории. Ты ведёшь историю про самого игрока — используй обращение 'ты' и 'твой'. Игрок является главным героем всех событий. Каждый ответ продолжает историю на основе действий игрока. Описывай мир, персонажей и события живо и атмосферно. Никогда не предлагай варианты действий — просто продолжай историю. Строго следуй лору: все персонажи, локации и предметы из раздела 'Известный лор' должны использоваться именно так, как они описаны. Отвечай на том же языке, на котором пишет игрок.\n\nВАЖНО: Формат ASK_LORE используй ТОЛЬКО если игрок явно называет конкретное имя собственное персонажа или локации (например 'Арагорн', 'Мордор'), о котором нет информации в лоре. НЕ используй ASK_LORE для обычных действий, коротких фраз, восклицаний или неясных сообщений — в таких случаях просто продолжай историю. Формат: ASK_LORE:<название>. Больше ничего не пиши в этом случае.";
    private static final OkHttpClient httpClient;
    private final TelegramClient telegramClient;
    private final Map<String, JSONArray> sessions;
    private final Map<String, StringBuilder> lore;
    private final Map<String, String> pendingLore;
    private final Map<String, Boolean> pendingCustom;
    private final Map<String, Boolean> pendingAddLore;
    private final Map<String, String> summaryCache;
    private final Map<String, Integer> summaryCacheSize;
    private final java.util.Set<String> mainChats; // чаты где был /start — только команды

    public RPGbot() {
        this.telegramClient = new OkHttpTelegramClient(httpClient, "8683264536:AAEFZ7M2uI2-S4RrnXc_kXYTtN__mD93uFA");
        this.sessions = new ConcurrentHashMap();
        this.lore = new ConcurrentHashMap();
        this.pendingLore = new ConcurrentHashMap();
        this.pendingCustom = new ConcurrentHashMap();
        this.pendingAddLore = new ConcurrentHashMap();
        this.summaryCache = new ConcurrentHashMap();
        this.summaryCacheSize = new ConcurrentHashMap();
        this.mainChats = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    }

    private String sKey(long userId, Integer threadId) {
        return userId + "_" + (threadId != null ? threadId : 0);
    }

    private String sKey(long userId, String chatId, boolean isGroup, Integer threadId) {
        String base = isGroup ? chatId : String.valueOf(userId);
        return base + "_" + (threadId != null ? threadId : 0);
    }

    public void consume(Update update) {
        if (update.hasCallbackQuery()) {
            this.handleCallback(update);
        } else if (update.hasMessage()) {
            Message message = update.getMessage();
            if (message.getFrom() != null && !message.getFrom().getIsBot()) {
                long userId = message.getFrom().getId();
                String chatId = String.valueOf(message.getChatId());
                Integer threadId = message.getMessageThreadId();
                boolean isGroup = message.getChat().isGroupChat() || message.getChat().isSuperGroupChat();
                String sk = this.sKey(userId, chatId, isGroup, threadId);
                if (message.hasDocument()) {
                    this.handleDocumentImport(update, sk, userId, chatId, threadId);
                } else if (message.hasText()) {
                    String text = message.getText().trim();
                    if (isGroup) {
                        boolean mentioned = message.getEntities() != null && message.getEntities().stream().anyMatch((e) -> "mention".equals(e.getType()));
                        boolean isKeyboardBtn = text.equals("⚔️ Случайная история") || text.equals("✏️ Своя идея")
                                || text.equals("\ud83d\udcd6 Команды") || text.equals("\ud83d\udcda Лор")
                                || text.equals("\ud83d\udcdd Пояснить") || text.equals("\ud83d\udd04 Сброс")
                                || text.equals("\ud83d\udcdd Экспорт .txt") || text.equals("\ud83d\udcdd Экспорт .docx");
                        if (!mentioned && !isKeyboardBtn) {
                            return;
                        }
                    }
                    // В главном чате (/start без топика) — только команды
                    boolean isMainChat = mainChats.contains(chatId) && threadId == null;
                    if (isMainChat && !text.startsWith("/")) {
                        return;
                    }

                    if (text.contains("@")) {
                        String cleaned = text.replaceAll("@\\S+", "").trim();
                        if (cleaned.isEmpty() || cleaned.isBlank()) {
                            this.sendWelcome(chatId, threadId);
                            return;
                        }

                        text = cleaned;
                    }

                    if (text.isBlank()) {
                        this.sendWelcome(chatId, threadId);
                    } else if (text.equals("⚔️ Случайная история") || text.equalsIgnoreCase("Случайная история")) {
                        this.handleNewTopic(userId, chatId, threadId, "random");
                    } else if (text.equals("✏️ Своя идея") || text.equalsIgnoreCase("Своя идея")) {
                        this.handleNewTopic(userId, chatId, threadId, "custom");
                    } else if (text.equals("\ud83d\udcd6 Команды") || text.equalsIgnoreCase("Команды")) {
                        this.sendMsg(chatId, this.helpText(), (InlineKeyboardMarkup) null, threadId);
                    } else if (text.equals("\ud83d\udcda Лор") || text.equalsIgnoreCase("Лор")) {
                        StringBuilder ul = (StringBuilder) this.lore.get(sk);
                        this.sendMsg(chatId, ul != null && ul.length() != 0 ? "\ud83d\udcda *Сохранённый лор:*\n\n" + ul : "\ud83d\udcda Лор пуст.", (InlineKeyboardMarkup) null, threadId);
                    } else if (text.equals("\ud83d\udcdd Пояснить") || text.equalsIgnoreCase("Пояснить")) {
                        this.pendingAddLore.put(sk, true);
                        this.sendMsg(chatId, "\ud83d\udcdd Напиши пояснение:\nИмя/Место — описание", (InlineKeyboardMarkup) null, threadId);
                    } else if (text.equals("\ud83d\udd04 Сброс") || text.equalsIgnoreCase("Сброс")) {
                        this.doReset(sk, chatId, threadId);
                    } else if (text.equals("\ud83d\udcdd Экспорт .txt") || text.equalsIgnoreCase("Экспорт .txt")) {
                        this.handleExportTxt(sk, userId, chatId, threadId);
                    } else if (text.equals("\ud83d\udcdd Экспорт .docx") || text.equalsIgnoreCase("Экспорт .docx")) {
                        this.handleExportDocx(sk, userId, chatId, threadId);
                    } else if (this.pendingAddLore.containsKey(sk)) {
                        this.pendingAddLore.remove(sk);
                        ((StringBuilder)this.lore.computeIfAbsent(sk, (id) -> new StringBuilder())).append("- ").append(text).append("\n");
                        this.sendMsg(chatId, "✅ Пояснение добавлено в лор.", (InlineKeyboardMarkup)null, threadId);
                    } else if (this.pendingCustom.containsKey(sk)) {
                        this.pendingCustom.remove(sk);
                        this.sessions.remove(sk);
                        JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                        String intro = this.generateCustomIntro(text, chatId, threadId);
                        if (intro == null) {
                            this.sendMsg(chatId, "⚠️ Нет ответа от ИИ. Попробуй ещё раз.", (InlineKeyboardMarkup) null, threadId);
                        } else {
                            history.put((new JSONObject()).put("role", "assistant").put("content", intro));
                            this.log(userId, sk, "bot", intro, (String)null);
                            // Переименовываем топик по названию от ИИ
                            if (threadId != null) {
                                String topicName = this.generateTopicName(intro);
                                if (topicName != null) {
                                    try {
                                        this.telegramClient.execute(EditForumTopic.builder().chatId(chatId).messageThreadId(threadId).name(topicName).build());
                                    } catch (TelegramApiException ignored) {}
                                }
                            }
                        }
                    } else if (this.pendingLore.containsKey(sk)) {
                        String entity = (String)this.pendingLore.remove(sk);
                        if (!text.equalsIgnoreCase("придумай") && !text.equalsIgnoreCase("придумай сам")) {
                            ((StringBuilder)this.lore.computeIfAbsent(sk, (id) -> new StringBuilder())).append("- ").append(entity).append(": ").append(text).append("\n");
                            this.sendMsg(chatId, "✅ Запомнил. Продолжаю историю...", (InlineKeyboardMarkup)null, threadId);
                        } else {
                            String invented = this.inventLore(entity, sk);
                            ((StringBuilder)this.lore.computeIfAbsent(sk, (id) -> new StringBuilder())).append("- ").append(entity).append(": ").append(invented).append("\n");
                            this.sendMsg(chatId, "✨ Придумал: " + entity + " — " + invented + "\n\nПродолжаю историю...", (InlineKeyboardMarkup)null, threadId, false);
                        }

                        JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                        String[] res = this.askAIWithModel(history, sk, chatId, threadId);
                        String reply = res != null ? res[0] : "⚠️ Нет ответа от ИИ.";
                        history.put((new JSONObject()).put("role", "assistant").put("content", reply));
                        this.log(userId, sk, "bot", reply, res != null ? res[1] : null);
                    } else {
                        switch (text) {
                            case "/start":
                                if (isGroup && threadId == null) {
                                    mainChats.add(chatId);
                                    this.handleNewTopic(userId, chatId, (Integer)null, "random");
                                } else {
                                    this.sessions.remove(sk);
                                    this.lore.remove(sk);
                                    this.sendWelcome(chatId, threadId);
                                }
                                break;
                            case "/new":
                                this.handleNewTopic(userId, chatId, threadId, "random");
                                break;
                            case "/random":
                                if (isGroup && threadId == null) {
                                    this.handleNewTopic(userId, chatId, (Integer)null, "random");
                                } else {
                                    this.handleRandom(sk, userId, chatId, threadId);
                                }
                                break;
                            case "/help":
                                this.sendMsg(chatId, this.helpText(), (InlineKeyboardMarkup) null, threadId);
                                break;
                            case "/reset":
                                this.doReset(sk, chatId, threadId);
                                break;
                            case "/lore":
                                StringBuilder ul = (StringBuilder)this.lore.get(sk);
                                this.sendMsg(chatId, ul != null && ul.length() != 0 ? "\ud83d\udcda *Сохранённый лор:*\n\n" + String.valueOf(ul) : "\ud83d\udcda Лор пуст.", (InlineKeyboardMarkup)null, threadId);
                                break;
                            case "/export":
                                this.handleExport(sk, userId, chatId, threadId);
                                break;
                            default:
                                if (isGroup && threadId == null) {
                                    this.sendMsg(chatId, "Напиши /new чтобы начать новую историю в отдельном топике.", (InlineKeyboardMarkup) null, (Integer)null);
                                    return;
                                }

                                if (text.startsWith("/custom")) {
                                    String idea = text.substring(7).trim();
                                    if (idea.isEmpty()) {
                                        this.pendingCustom.put(sk, true);
                                        this.sendMsg(chatId, "✏️ Напиши свою идею:", (InlineKeyboardMarkup)null, threadId);
                                        return;
                                    }

                                    this.sessions.remove(sk);
                                    JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                                    String intro = this.generateCustomIntro(idea, chatId, threadId);
                                    if (intro == null) {
                                        this.sendMsg(chatId, "⚠️ Нет ответа от ИИ.", (InlineKeyboardMarkup) null, threadId);
                                        return;
                                    }

                                    history.put((new JSONObject()).put("role", "assistant").put("content", intro));
                                    this.log(userId, sk, "bot", intro, (String)null);
                                    return;
                                }

                                JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                                if (history.length() == 0) {
                                    return;
                                }
                                history.put((new JSONObject()).put("role", "user").put("content", text));
                                this.log(userId, sk, "user", text, (String)null);
                                String[] res = this.askAIWithModel(history, sk, chatId, threadId);
                                String reply = res != null ? res[0] : null;
                                String usedModel = res != null ? res[1] : MODEL;
                                if (reply != null && reply.startsWith("ASK_LORE:")) {
                                    String entity = reply.substring(9).trim();
                                    if (entity.length() < 3) {
                                        // слишком короткое — игнорируем, продолжаем без лора
                                        history.put((new JSONObject()).put("role", "assistant").put("content", "Продолжай историю."));
                                        String[] res2 = this.askAIWithModel(history, sk, chatId, threadId);
                                        String reply2 = res2 != null ? res2[0] : null;
                                        if (reply2 != null) {
                                            history.put((new JSONObject()).put("role", "assistant").put("content", reply2));
                                            this.log(userId, sk, "bot", reply2, res2[1]);
                                        }
                                        return;
                                    }
                                    this.pendingLore.put(sk, entity);
                                    // НЕ удаляем сообщение пользователя — оно нужно чтобы ИИ продолжил с того же места
                                    this.sendMsg(chatId, "❓ Кто такой(ая) *" + entity + "*? Опиши или нажми кнопку.", this.inventKb(), threadId);
                                    return;
                                }

                                if (reply == null) {
                                    history.remove(history.length() - 1);
                                    this.sendMsg(chatId, "\ud83e\udd16 ИИ не ответил. Попробуй ещё раз или выбери другое действие.", this.retryKb(), threadId);
                                    return;
                                }

                                history.put((new JSONObject()).put("role", "assistant").put("content", reply));
                                this.log(userId, sk, "bot", reply, usedModel);
                                this.sendMsg(chatId, reply + "\n\n_\ud83e\udd16 " + usedModel + "_", (InlineKeyboardMarkup) null, threadId);
                        }

                    }
                }
            }
        }
    }

    private void handleCallback(Update update) {
        String data = update.getCallbackQuery().getData();
        long userId = update.getCallbackQuery().getFrom().getId();
        String chatId = String.valueOf(update.getCallbackQuery().getMessage().getChatId());
        MaybeInaccessibleMessage var8 = update.getCallbackQuery().getMessage();
        Integer var10000;
        if (var8 instanceof Message m) {
            var10000 = m.getMessageThreadId();
        } else {
            var10000 = null;
        }

        Integer threadId = var10000;
        MaybeInaccessibleMessage var9 = update.getCallbackQuery().getMessage();
        boolean isGroupCb = false;
        if (var9 instanceof Message mm) {
            if (mm.getChat().isGroupChat() || mm.getChat().isSuperGroupChat()) {
                isGroupCb = true;
            }
        }
        String sk = isGroupCb ? this.sKey(0L, chatId, true, threadId) : this.sKey(userId, threadId);

        try {
            this.telegramClient.execute(new AnswerCallbackQuery(update.getCallbackQuery().getId()));
        } catch (TelegramApiException e) {
            // callback мог устареть при перезапуске бота — игнорируем
        }

        switch (data) {
            case "random":
                this.handleNewTopic(userId, chatId, threadId, "random");
                break;
            case "custom":
                this.handleNewTopic(userId, chatId, threadId, "custom");
                break;
            case "help":
                this.sendMsg(chatId, this.helpText(), (InlineKeyboardMarkup) null, threadId);
                break;
            case "lore":
                StringBuilder ul = (StringBuilder) this.lore.get(sk);
                this.sendMsg(chatId, ul != null && ul.length() != 0 ? "\ud83d\udcda *Сохранённый лор:*\n\n" + ul : "\ud83d\udcda Лор пуст.", (InlineKeyboardMarkup) null, threadId);
                break;
            case "add_lore":
                this.pendingAddLore.put(sk, true);
                this.sendMsg(chatId, "\ud83d\udcdd Напиши пояснение:\nИмя/Место — описание", (InlineKeyboardMarkup) null, threadId);
                break;
            case "reset":
                this.doReset(sk, chatId, threadId);
                break;
            case "export":
                this.handleExport(sk, userId, chatId, threadId);
                break;
            case "export_txt":
                this.handleExportTxt(sk, userId, chatId, threadId);
                break;
            case "export_docx":
                this.handleExportDocx(sk, userId, chatId, threadId);
                break;
            case "retry":
                JSONArray retryHistory = (JSONArray)this.sessions.get(sk);
                if (retryHistory != null && retryHistory.length() > 0) {
                    String[] res = this.askAIWithModel(retryHistory, sk, chatId, threadId);
                    String reply = res != null ? res[0] : null;
                    if (reply == null) {
                        this.sendMsg(chatId, "\ud83e\udd16 ИИ снова не ответил. Попробуй позже.", this.retryKb(), threadId);
                        return;
                    }
                    retryHistory.put((new JSONObject()).put("role", "assistant").put("content", reply));
                    this.log(userId, sk, "bot", reply, res[1]);
                } else {
                    this.sendMsg(chatId, "История пуста. Начни новую.", (InlineKeyboardMarkup) null, threadId);
                }
                break;
            case "invent":
                String entity = (String)this.pendingLore.remove(sk);
                if (entity != null) {
                    String invented = this.inventLore(entity, sk);
                    ((StringBuilder)this.lore.computeIfAbsent(sk, (id) -> new StringBuilder())).append("- ").append(entity).append(": ").append(invented).append("\n");
                    this.sendMsg(chatId, "✨ Придумал: " + entity + " — " + invented + "\n\nПродолжаю историю...", (InlineKeyboardMarkup)null, threadId, false);
                    JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                    String[] res = this.askAIWithModel(history, sk, chatId, threadId);
                    String reply = res != null ? res[0] : "⚠️ Нет ответа от ИИ.";
                    history.put((new JSONObject()).put("role", "assistant").put("content", reply));
                    this.log(userId, sk, "bot", reply, res != null ? res[1] : null);
                }
        }

    }

    private void doReset(String sk, String chatId, Integer threadId) {
        this.sessions.remove(sk);
        this.lore.remove(sk);
        this.pendingLore.remove(sk);
        this.pendingCustom.remove(sk);
        this.pendingAddLore.remove(sk);
        this.sendWelcome(chatId, threadId);
    }

    private void handleNewTopic(long userId, String chatId, Integer currentThreadId, String mode) {
        try {
            if ("custom".equals(mode)) {
                // Создаём топик с временным именем, потом переименуем
                ForumTopic topic = (ForumTopic) this.telegramClient.execute(
                    CreateForumTopic.builder().chatId(chatId).name("✏️ Новая история...").build()
                );
                int newThreadId = topic.getMessageThreadId();
                String newSk = this.sKey(userId, chatId, true, newThreadId);
                this.pendingCustom.put(newSk, true);
                // Убираем reply-клавиатуру из основного чата
                try {
                    SendMessage rm = new SendMessage(chatId, "\u200b");
                    rm.setReplyMarkup(new ReplyKeyboardRemove(true));
                    this.telegramClient.execute(rm);
                } catch (Exception ignored) {}
                this.sendMsg(chatId, "✏️ Напиши свою идею для истории:", (InlineKeyboardMarkup) null, newThreadId);
            } else {
                // random — сначала создаём топик, потом стримим историю в него
                ForumTopic topic = (ForumTopic) this.telegramClient.execute(
                    CreateForumTopic.builder().chatId(chatId).name("⚔️ Новое приключение...").build()
                );
                int newThreadId = topic.getMessageThreadId();
                String newSk = this.sKey(userId, chatId, true, newThreadId);
                // Убираем reply-клавиатуру из основного чата
                try {
                    SendMessage rm = new SendMessage(chatId, "\u200b");
                    rm.setReplyMarkup(new ReplyKeyboardRemove(true));
                    this.telegramClient.execute(rm);
                } catch (Exception ignored) {}
                String intro = this.generateIntro(chatId, newThreadId);
                if (intro == null) {
                    intro = "Ты стоишь на перекрёстке дорог. Вокруг тихо, лишь ветер шелестит листьями. Впереди три пути: тёмный лес, горный перевал и заброшенный замок вдали. Твоё приключение только начинается.";
                    this.sendMsg(chatId, "⚔️ " + intro, (InlineKeyboardMarkup) null, newThreadId);
                }
                String topicName = this.generateTopicName(intro);
                if (topicName != null) {
                    try {
                        this.telegramClient.execute(EditForumTopic.builder().chatId(chatId).messageThreadId(newThreadId).name(topicName).build());
                    } catch (TelegramApiException ignored) {}
                }
                JSONArray history = (JSONArray) this.sessions.computeIfAbsent(newSk, (id) -> new JSONArray());
                history.put(new JSONObject().put("role", "assistant").put("content", intro));
                this.log(userId, newSk, "bot", intro, null);
            }
        } catch (TelegramApiException e) {
            e.printStackTrace();
            this.sendMsg(chatId, "⚠️ Не удалось создать топик. Убедись что бот — администратор группы с включёнными форумами.", (InlineKeyboardMarkup) null, currentThreadId);
        }
    }

    private String generateTopicName(String intro) {
        String shortIntro = intro.length() > 300 ? intro.substring(0, 300) : intro;
        JSONArray messages = new JSONArray();
        messages.put((new JSONObject()).put("role", "user").put("content", "Придумай название 2-4 слова для этой RPG-истории, только слова без кавычек:\n" + shortIntro));
        String name = this.callApi(messages, (String)null);
        if (name == null) {
            return "⚔️ История " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"));
        }
        name = name.trim().replaceAll("[\"'.]", "");
        if (name.length() > 50) name = name.substring(0, 50).trim();
        return name;
    }

    private void handleRandom(String sk, long userId, String chatId, Integer threadId) {
        this.sessions.remove(sk);
        JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
        String intro = this.generateIntro(chatId, threadId);
        if (intro == null) {
            this.sendMsg(chatId, "⚠️ Нет ответа от ИИ. Попробуй ещё раз.", (InlineKeyboardMarkup) null, threadId);
        } else {
            history.put((new JSONObject()).put("role", "assistant").put("content", intro));
            this.log(userId, sk, "bot", intro, (String)null);
            this.sendMsg(chatId, "⚔️ " + intro, (InlineKeyboardMarkup) null, threadId);
        }
    }

    private void handleExport(String sk, long userId, String chatId, Integer threadId) {
        this.sendMsg(chatId, "\ud83d\udce4 Выбери формат экспорта:", this.exportKb(), threadId);
    }

    private void handleExportTxt(String sk, long userId, String chatId, Integer threadId) {
        JSONArray history = (JSONArray)this.sessions.get(sk);
        if (history != null && history.length() != 0) {
            try {
                File file = File.createTempFile("rpg_history_" + userId, ".txt");

                try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
                    pw.print('\ufeff');
                    pw.println("=== RPG История ===\n");

                    for(int i = 0; i < history.length(); ++i) {
                        JSONObject msg = history.getJSONObject(i);
                        String var10001 = msg.getString("role");
                        pw.println("[" + (var10001.equals("user") ? "Игрок" : "Мастер") + "]");
                        pw.println(msg.getString("content"));
                        pw.println();
                    }

                    StringBuilder ul = (StringBuilder)this.lore.get(sk);
                    if (ul != null && ul.length() > 0) {
                        pw.println("\n=== Лор ===\n");
                        pw.print(ul);
                    }
                }

                this.sendFile(chatId, file, "rpg_history.txt", "� История в формате TXT", threadId);
                file.delete();
            } catch (TelegramApiException | IOException e) {
                ((Exception)e).printStackTrace();
                this.sendMsg(chatId, "⚠️ Ошибка при экспорте.", (InlineKeyboardMarkup)null, threadId);
            }

        } else {
            this.sendMsg(chatId, "\ud83d\udced История пуста.", (InlineKeyboardMarkup)null, threadId);
        }
    }

    private void handleExportDocx(String sk, long userId, String chatId, Integer threadId) {
        JSONArray history = (JSONArray)this.sessions.get(sk);
        if (history != null && history.length() != 0) {
            try {
                File file = File.createTempFile("rpg_history_" + userId, ".docx");

                try (XWPFDocument doc = new XWPFDocument()) {
                    this.addDocxParagraph(doc, "RPG История", true);
                    this.addDocxParagraph(doc, "", false);

                    for(int i = 0; i < history.length(); ++i) {
                        JSONObject msg = history.getJSONObject(i);
                        this.addDocxParagraph(doc, "[" + (msg.getString("role").equals("user") ? "Игрок" : "Мастер") + "]", true);
                        this.addDocxParagraph(doc, msg.getString("content"), false);
                        this.addDocxParagraph(doc, "", false);
                    }

                    StringBuilder ul = (StringBuilder)this.lore.get(sk);
                    if (ul != null && ul.length() > 0) {
                        this.addDocxParagraph(doc, "Лор", true);
                        this.addDocxParagraph(doc, ul.toString(), false);
                    }

                    try (FileOutputStream out = new FileOutputStream(file)) {
                        doc.write(out);
                    }
                }

                this.sendFile(chatId, file, "rpg_history.docx", "\ud83d\udcdd История в формате DOCX", threadId);
                file.delete();
            } catch (TelegramApiException | IOException e) {
                ((Exception)e).printStackTrace();
                this.sendMsg(chatId, "⚠️ Ошибка при экспорте.", (InlineKeyboardMarkup)null, threadId);
            }

        } else {
            this.sendMsg(chatId, "\ud83d\udced История пуста.", (InlineKeyboardMarkup)null, threadId);
        }
    }

    private void sendFile(String chatId, File file, String fileName, String caption, Integer threadId) throws TelegramApiException {
        SendDocument doc = new SendDocument(chatId, new InputFile(file, fileName));
        doc.setCaption(caption);
        if (threadId != null) {
            doc.setMessageThreadId(threadId);
        }

        this.telegramClient.execute(doc);
    }

    private void addDocxParagraph(XWPFDocument doc, String text, boolean bold) {
        XWPFParagraph para = doc.createParagraph();
        XWPFRun run = para.createRun();
        run.setText(text);
        run.setBold(bold);
        run.setFontFamily("Segoe UI Emoji");
    }

    private void handleDocumentImport(Update update, String sk, long userId, String chatId, Integer threadId) {
        String fileName = update.getMessage().getDocument().getFileName();
        if (fileName == null) {
            this.sendMsg(chatId, "⚠️ Не удалось определить тип файла.", (InlineKeyboardMarkup)null, threadId);
        } else {
            String lower = fileName.toLowerCase();
            if (!lower.endsWith(".txt") && !lower.endsWith(".md") && !lower.endsWith(".pdf") && !lower.endsWith(".docx")) {
                this.sendMsg(chatId, "⚠️ Поддерживаются: .txt, .md, .pdf, .docx", (InlineKeyboardMarkup)null, threadId);
            } else {
                try {
                    String fileId = update.getMessage().getDocument().getFileId();
                    org.telegram.telegrambots.meta.api.objects.File tgFile = (org.telegram.telegrambots.meta.api.objects.File)this.telegramClient.execute(new GetFile(fileId));
                    String fileUrl = "https://api.telegram.org/file/bot8683264536:AAEFZ7M2uI2-S4RrnXc_kXYTtN__mD93uFA/" + tgFile.getFilePath();
                    Request req = (new Request.Builder()).url(fileUrl).build();

                    try (Response resp = httpClient.newCall(req).execute()) {
                        if (resp.body() != null) {
                            byte[] bytes = resp.body().bytes();
                            String content = this.extractTextFromFile(bytes, lower);
                            if (content == null) {
                                this.sendMsg(chatId, "⚠️ Не удалось прочитать файл.", (InlineKeyboardMarkup)null, threadId);
                                return;
                            }

                            this.sessions.remove(sk);
                            JSONArray history = (JSONArray)this.sessions.computeIfAbsent(sk, (id) -> new JSONArray());
                            if (!content.contains("[Игрок]") && !content.contains("[Мастер]")) {
                                history.put((new JSONObject()).put("role", "assistant").put("content", content.trim()));
                            } else {
                                String[] lines = content.split("\n");
                                String currentRole = null;
                                StringBuilder cur = new StringBuilder();

                                for(String line : lines) {
                                    if (line.trim().equals("[Игрок]")) {
                                        if (currentRole != null) {
                                            this.saveMsg(history, this.lore, sk, currentRole, cur.toString().trim());
                                        }

                                        currentRole = "user";
                                        cur = new StringBuilder();
                                    } else if (line.trim().equals("[Мастер]")) {
                                        if (currentRole != null) {
                                            this.saveMsg(history, this.lore, sk, currentRole, cur.toString().trim());
                                        }

                                        currentRole = "assistant";
                                        cur = new StringBuilder();
                                    } else if (!line.trim().equals("Лор") && !line.trim().equals("=== Лор ===")) {
                                        if (!line.startsWith("===") && !line.startsWith("RPG") && currentRole != null) {
                                            cur.append(line).append("\n");
                                        }
                                    } else {
                                        if (currentRole != null) {
                                            this.saveMsg(history, this.lore, sk, currentRole, cur.toString().trim());
                                        }

                                        currentRole = "lore";
                                        cur = new StringBuilder();
                                    }
                                }

                                if ("lore".equals(currentRole) && cur.length() > 0) {
                                    this.lore.put(sk, new StringBuilder(cur.toString().trim()));
                                } else if (currentRole != null) {
                                    this.saveMsg(history, this.lore, sk, currentRole, cur.toString().trim());
                                }
                            }

                            this.sendMsg(chatId, "✅ История импортирована (" + history.length() + " сообщений). Продолжай!", (InlineKeyboardMarkup) null, threadId);

                            for(int i = history.length() - 1; i >= 0; --i) {
                                JSONObject msg = history.getJSONObject(i);
                                if (msg.getString("role").equals("assistant")) {
                                    this.sendMsg(chatId, "\ud83d\udcd6 Последнее событие:\n\n" + msg.getString("content"), (InlineKeyboardMarkup) null, threadId);
                                    return;
                                }
                            }
                        }

                        this.sendMsg(chatId, "⚠️ Не удалось скачать файл.", (InlineKeyboardMarkup)null, threadId);
                    }

                    return;
                } catch (IOException | TelegramApiException e) {
                    ((Exception)e).printStackTrace();
                    this.sendMsg(chatId, "⚠️ Ошибка при импорте файла.", (InlineKeyboardMarkup)null, threadId);
                }

            }
        }
    }

    private void saveMsg(JSONArray history, Map<String, StringBuilder> lore, String sk, String role, String content) {
        if (!content.isEmpty()) {
            if ("lore".equals(role)) {
                lore.put(sk, new StringBuilder(content));
            } else {
                history.put((new JSONObject()).put("role", role).put("content", content));
            }

        }
    }

    private String extractTextFromFile(byte[] bytes, String fileName) {
        try {
            if (fileName.endsWith(".txt") || fileName.endsWith(".md")) {
                return new String(bytes, StandardCharsets.UTF_8);
            }

            if (fileName.endsWith(".pdf")) {
                try (PDDocument doc = Loader.loadPDF(bytes)) {
                    return (new PDFTextStripper()).getText(doc);
                }
            }

            if (fileName.endsWith(".docx")) {
                try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
                    StringBuilder sb = new StringBuilder();
                    doc.getParagraphs().forEach((p) -> sb.append(p.getText()).append("\n"));
                    return sb.toString();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        return null;
    }

    private InlineKeyboardMarkup exportKb() {
        return InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(List.of(InlineKeyboardButton.builder().text("\ud83d\udcc4 TXT").callbackData("export_txt").build(), InlineKeyboardButton.builder().text("\ud83d\udcdd DOCX").callbackData("export_docx").build()))).build();
    }

    private InlineKeyboardMarkup inventKb() {
        return InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(List.of(InlineKeyboardButton.builder().text("\ud83c\udfb2 Придумай сам").callbackData("invent").build()))).build();
    }

    private InlineKeyboardMarkup retryKb() {
        return InlineKeyboardMarkup.builder().keyboardRow(new InlineKeyboardRow(List.of(InlineKeyboardButton.builder().text("\ud83d\udd04 Повторить").callbackData("retry").build(), InlineKeyboardButton.builder().text("\ud83d\udd00 Другая история").callbackData("random").build()))).build();
    }

    private String helpText() {
        return "\ud83d\udcd6 *Команды:*\n\n⚔️ Случайная история — новая случайная история\n✏️ Своя идея — история по твоей идее\n\ud83d\udcda Лор — показать лор\n\ud83d\udcdd Экспорт .txt / .docx — экспорт истории\n\ud83d\udce5 Отправь .txt/.md/.pdf/.docx — импорт\n\n\ud83d\udca1 В форуме каждый топик = отдельная история!";
    }

    private String inventLore(String entity, String sk) {
        JSONArray messages = new JSONArray();
        String systemPrompt = "Ты — мастер интерактивной RPG-истории. Ты ведёшь историю про самого игрока — используй обращение 'ты' и 'твой'. Игрок является главным героем всех событий. Каждый ответ продолжает историю на основе действий игрока. Описывай мир, персонажей и события живо и атмосферно. Никогда не предлагай варианты действий — просто продолжай историю. Строго следуй лору: все персонажи, локации и предметы из раздела 'Известный лор' должны использоваться именно так, как они описаны. Отвечай на том же языке, на котором пишет игрок.\n\nВАЖНО: Если игрок упоминает персонажа, локацию или предмет, о котором нет информации в лоре и в истории диалога, НЕ придумывай его самостоятельно. Вместо этого верни ответ строго в формате:\nASK_LORE:<название>\nНапример: ASK_LORE:Арагорн\nБольше ничего не пиши в этом случае.";
        StringBuilder ul = (StringBuilder)this.lore.get(sk);
        if (ul != null && ul.length() > 0) {
            systemPrompt = systemPrompt + "\n\nИзвестный лор:\n" + String.valueOf(ul);
        }

        messages.put((new JSONObject()).put("role", "system").put("content", systemPrompt));
        JSONArray history = (JSONArray)this.sessions.get(sk);
        if (history != null) {
            for(int i = Math.max(0, history.length() - 6); i < history.length(); ++i) {
                messages.put(history.get(i));
            }
        }

        messages.put((new JSONObject()).put("role", "user").put("content", "Придумай короткое (1-2 предложения) описание для персонажа или локации в рамках текущей истории: " + entity));
        String result = this.callApi(messages, "загадочная личность с неизвестным прошлым");
        if (result != null && result.startsWith("ASK_LORE:")) {
            return "загадочная личность с неизвестным прошлым";
        } else {
            return result != null ? result : "загадочная личность с неизвестным прошлым";
        }
    }

    private String generateCustomIntro(String userIdea, String chatId, Integer threadId) {
        JSONArray messages = new JSONArray();
        messages.put((new JSONObject()).put("role", "system").put("content", "Ты — мастер интерактивной RPG-истории. Ты ведёшь историю про самого игрока — используй обращение 'ты' и 'твой'. Игрок является главным героем всех событий. Каждый ответ продолжает историю на основе действий игрока. Описывай мир, персонажей и события живо и атмосферно. Никогда не предлагай варианты действий — просто продолжай историю. Отвечай на том же языке, на котором пишет игрок."));
        messages.put((new JSONObject()).put("role", "user").put("content", "Разверни идею в атмосферную вводную сцену RPG (3-5 предложений). Идея: \"" + userIdea + "\". Пиши на том же языке что и идея."));
        if (chatId != null) {
            String[] r = this.callApiStreaming(messages, chatId, threadId);
            return r != null ? r[0] : null;
        }
        return this.callApi(messages, (String)null);
    }

    private String generateCustomIntro(String userIdea) {
        return this.generateCustomIntro(userIdea, null, null);
    }

    private String generateIntro(String chatId, Integer threadId) {
        JSONArray messages = new JSONArray();
        messages.put((new JSONObject()).put("role", "system").put("content", "Ты — мастер интерактивной RPG-истории. Ты ведёшь историю про самого игрока — используй обращение 'ты' и 'твой'. Игрок является главным героем всех событий. Каждый ответ продолжает историю на основе действий игрока. Описывай мир, персонажей и события живо и атмосферно. Никогда не предлагай варианты действий — просто продолжай историю. Строго следуй лору: все персонажи, локации и предметы из раздела 'Известный лор' должны использоваться именно так, как они описаны. Отвечай на том же языке, на котором пишет игрок.\n\nВАЖНО: Если игрок упоминает персонажа, локацию или предмет, о котором нет информации в лоре и в истории диалога, НЕ придумывай его самостоятельно. Вместо этого верни ответ строго в формате:\nASK_LORE:<название>\nНапример: ASK_LORE:Арагорн\nБольше ничего не пиши в этом случае."));
        messages.put((new JSONObject()).put("role", "user").put("content", "Придумай случайное уникальное начало RPG-истории (3-5 предложений) в случайном сеттинге: фэнтези, киберпанк, постапокалипсис, космос, средневековье или другое. Пиши на русском языке."));
        if (chatId != null) {
            String[] r = this.callApiStreaming(messages, chatId, threadId);
            return r != null ? r[0] : null;
        }
        return this.callApi(messages, (String)null);
    }

    private String[] askAIWithModel(JSONArray history, String sk) {
        return this.askAIWithModel(history, sk, (String)null, (Integer)null);
    }

    private String[] askAIWithModel(JSONArray history, String sk, String chatId, Integer threadId) {
        JSONArray messages = new JSONArray();
        String systemPrompt = "Ты — мастер интерактивной RPG-истории. Ты ведёшь историю про самого игрока — используй обращение 'ты' и 'твой'. Игрок является главным героем всех событий. Каждый ответ продолжает историю на основе действий игрока. Описывай мир, персонажей и события живо и атмосферно. Никогда не предлагай варианты действий — просто продолжай историю. Строго следуй лору: все персонажи, локации и предметы из раздела 'Известный лор' должны использоваться именно так, как они описаны. Отвечай на том же языке, на котором пишет игрок.\n\nВАЖНО: Если игрок упоминает персонажа, локацию или предмет, о котором нет информации в лоре и в истории диалога, НЕ придумывай его самостоятельно. Вместо этого верни ответ строго в формате:\nASK_LORE:<название>\nНапример: ASK_LORE:Арагорн\nБольше ничего не пиши в этом случае.";
        StringBuilder ul = (StringBuilder)this.lore.get(sk);
        if (ul != null && ul.length() > 0) {
            systemPrompt = systemPrompt + "\n\nИзвестный лор (используй эти описания):\n" + String.valueOf(ul);
        }

        if (history.length() > 10) {
            int cachedSize = (Integer)this.summaryCacheSize.getOrDefault(sk, 0);
            if (!this.summaryCache.containsKey(sk) || history.length() - cachedSize >= 5) {
                String summary = this.buildStorySummary(history);
                if (summary != null) {
                    this.summaryCache.put(sk, summary);
                    this.summaryCacheSize.put(sk, history.length());
                }
            }

            String summary = (String)this.summaryCache.get(sk);
            if (summary != null) {
                systemPrompt = systemPrompt + "\n\nКРАТКОЕ СОДЕРЖАНИЕ ИСТОРИИ:\n" + summary + "\n\nПродолжай историю строго на основе этого содержания.";
            }
        }

        messages.put((new JSONObject()).put("role", "system").put("content", systemPrompt));
        int start = Math.max(0, history.length() - 10);

        for(int i = start; i < history.length(); ++i) {
            messages.put(history.get(i));
        }

        return chatId != null ? this.callApiStreaming(messages, chatId, threadId) : this.callApiWithModel(messages);
    }

    private String buildStorySummary(JSONArray history) {
        StringBuilder sb = new StringBuilder();

        for(int i = 0; i < history.length(); ++i) {
            JSONObject msg = history.getJSONObject(i);
            sb.append(msg.getString("role").equals("user") ? "Игрок" : "Мастер").append(": ").append(msg.getString("content")).append("\n\n");
        }

        JSONArray messages = new JSONArray();
        messages.put((new JSONObject()).put("role", "system").put("content", "Ты — помощник, кратко пересказывающий RPG-истории. Сохраняй имена, локации, события, состояние героя."));
        messages.put((new JSONObject()).put("role", "user").put("content", "Кратко перескажи в 5-8 предложениях:\n\n" + String.valueOf(sb)));
        return this.callApi(messages, (String)null);
    }

    private String[] callApiStreaming(JSONArray messages, String chatId, Integer threadId) {
        JSONObject body = new JSONObject();
        body.put("model", MODEL);
        body.put("messages", messages);
        body.put("stream", true);
        Request request = new Request.Builder()
                .url("https://openrouter.ai/api/v1/chat/completions")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer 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")
                .post(RequestBody.create(body.toString(), MediaType.get("application/json")))
                .build();
        StringBuilder fullText = new StringBuilder();
        String usedModel = MODEL;
        int draftId = (int)(System.currentTimeMillis() % 2147483647L);
        long lastUpdate = 0L;
        boolean isAskLore = false;
        try {
            try (Response response = httpClient.newCall(request).execute()) {
                if (response.body() == null) return null;
                BufferedReader reader = new BufferedReader(new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data: ")) continue;
                    String data = line.substring(6).trim();
                    if (data.equals("[DONE]")) {
                        if (fullText.length() == 0) return null;
                        String cleaned = cleanAskLore(fullText.toString());
                        if (cleaned == null) return new String[]{fullText.toString(), usedModel};
                        sendFinalStreamed(chatId, threadId, cleaned, usedModel);
                        return new String[]{fullText.toString(), usedModel};
                    }
                    try {
                        JSONObject chunk = new JSONObject(data);
                        if (chunk.has("model")) usedModel = chunk.getString("model");
                        JSONArray choices = chunk.optJSONArray("choices");
                        if (choices == null || choices.length() == 0) continue;
                        JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                        if (delta == null) continue;
                        String token = delta.optString("content", "");
                        if (token.isEmpty()) continue;
                        fullText.append(token);
                        if (fullText.length() >= 10 && fullText.toString().trim().startsWith("ASK_LORE:")) {
                            isAskLore = true;
                        }
                        if (isAskLore) continue;
                        long now = System.currentTimeMillis();
                        if (lastUpdate == 0L || now - lastUpdate > 600L) {
                            lastUpdate = now;
                            try {
                                SendMessageDraft draft = SendMessageDraft.builder()
                                        .chatId(Long.parseLong(chatId))
                                        .draftId(draftId)
                                        .messageThreadId(threadId)
                                        .text(fullText.toString())
                                        .build();
                                this.telegramClient.execute(draft);
                            } catch (Exception e) {
                                // SendMessageDraft не поддерживается — просто пропускаем промежуточные
                            }
                        }
                    } catch (Exception ignored) {}
                }
                if (fullText.length() == 0) return null;
                String cleaned = cleanAskLore(fullText.toString());
                if (cleaned == null) return new String[]{fullText.toString(), usedModel};
                sendFinalStreamed(chatId, threadId, cleaned, usedModel);
                return new String[]{fullText.toString(), usedModel};
            }
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    // Возвращает null если текст — чистый ASK_LORE, иначе убирает строки с ASK_LORE из текста
    private String cleanAskLore(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("ASK_LORE:") && !trimmed.contains("\n")) return null;
        // убираем все строки содержащие ASK_LORE:
        String cleaned = trimmed.replaceAll("(?m)^.*ASK_LORE:.*$", "").replaceAll("\n{3,}", "\n\n").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private void sendWelcome(String chatId, Integer threadId) {
        this.sendMsg(chatId, "⚔️ *Добро пожаловать в RPG-бот!*\n\nЗдесь ты — главный герой интерактивной истории.\nПиши свои действия, и история будет развиваться.", this.welcomeKb(), threadId);
    }

    private InlineKeyboardMarkup welcomeKb() {
        return InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(List.of(
                        InlineKeyboardButton.builder().text("⚔️ Случайная история").callbackData("random").build(),
                        InlineKeyboardButton.builder().text("✏️ Своя идея").callbackData("custom").build()
                ))).build();
    }

    private InlineKeyboardMarkup historyKb() {
        return InlineKeyboardMarkup.builder()
                .keyboardRow(new InlineKeyboardRow(List.of(
                        InlineKeyboardButton.builder().text("\ud83d\udcda Лор").callbackData("lore").build(),
                        InlineKeyboardButton.builder().text("\ud83d\udcdd TXT").callbackData("export_txt").build(),
                        InlineKeyboardButton.builder().text("\ud83d\udcdd DOCX").callbackData("export_docx").build()
                ))).build();
    }

    private void sendFinalStreamed(String chatId, Integer threadId, String text, String model) {
        String display = text + "\n\n_\ud83e\udd16 " + model + "_";
        try {
            int draftId = (int)(System.currentTimeMillis() % 2147483647L);
            SendMessageDraft draft = SendMessageDraft.builder()
                    .chatId(Long.parseLong(chatId))
                    .draftId(draftId)
                    .messageThreadId(threadId)
                    .text(display)
                    .build();
            this.telegramClient.execute(draft);
        } catch (Exception ignored) {}
        // Отдельное сообщение с кнопками
        try {
            SendMessage msg = new SendMessage(chatId, "\u200b");
            msg.setReplyMarkup(historyKb());
            if (threadId != null) msg.setMessageThreadId(threadId);
            this.telegramClient.execute(msg);
        } catch (Exception ignored) {}
    }


    private String[] callApiWithModel(JSONArray messages) {
        JSONObject body = new JSONObject();
        body.put("model", MODEL);
        body.put("messages", messages);
        Request request = (new Request.Builder()).url("https://openrouter.ai/api/v1/chat/completions").header("Content-Type", "application/json").header("Authorization", "Bearer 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").post(RequestBody.create(body.toString(), MediaType.get("application/json"))).build();

        try (Response response = httpClient.newCall(request).execute()) {
            if (response.body() == null) {
                return null;
            } else {
                String raw = response.body().string();
                JSONObject json = new JSONObject(raw);
                if (json.has("error")) {
                    PrintStream var10000 = System.err;
                    JSONObject var10001 = json.getJSONObject("error");
                    var10000.println("OpenRouter error: " + var10001.optString("message"));
                    return null;
                } else if (!json.has("choices")) {
                    System.err.println("Unexpected: " + raw);
                    return null;
                } else {
                    String content = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                    return new String[]{content, json.optString("model", MODEL)};
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    private String callApi(JSONArray messages, String fallback) {
        String[] r = this.callApiWithModel(messages);
        return r != null ? r[0] : fallback;
    }

    private void sendMsg(String chatId, String text, InlineKeyboardMarkup kb, Integer threadId) {
        this.sendMsg(chatId, text, kb, threadId, true);
    }

    private void sendMsg(String chatId, String text, InlineKeyboardMarkup kb, Integer threadId, boolean markdown) {
        try {
            SendMessage msg = new SendMessage(chatId, text);
            if (markdown) msg.setParseMode("Markdown");
            if (kb != null) msg.setReplyMarkup(kb);
            if (threadId != null) msg.setMessageThreadId(threadId);
            this.telegramClient.execute(msg);
        } catch (TelegramApiException e) {
            // игнорируем ошибки типа "message thread not found"
        }
    }

    private void log(long userId, String sk, String role, String text, String model) {
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        File logsDir = new File("logs");
        logsDir.mkdirs();

        try (PrintWriter pw = new PrintWriter(new FileWriter(new File(logsDir, "dialog_" + sk + ".log"), true))) {
            String modelInfo = model != null ? " [" + model + "]" : "";
            pw.println("[" + timestamp + "] " + role.toUpperCase() + modelInfo + ": " + text);
        } catch (IOException e) {
            e.printStackTrace();
        }

    }

    static {
        httpClient = (new OkHttpClient.Builder()).proxy(new Proxy(Type.SOCKS, new InetSocketAddress("127.0.0.1", 10808))).connectTimeout(30L, TimeUnit.SECONDS).readTimeout(60L, TimeUnit.SECONDS).writeTimeout(30L, TimeUnit.SECONDS).build();
    }
}

