# Живий голос Софії

Голосовий режим працює як дзвінок: ти говориш — Софія відповідає голосом одразу, її можна перебити,
розмова йде сама, а текст зберігається в історію чату й пам'ять.

## Як це влаштовано

```
Телефон ──(APP_ACCESS_TOKEN)──▶ бекенд /v1/live/session ──(секретний ключ)──▶ Google / OpenAI
   ▲                                    │ одноразовий токен (діє 1–2 хв на старт)
   └──────── WebSocket з голосом ◀──────┘
```

- **Gemini Live** (`gemini-3.8-live`, безкоштовний рівень Google AI Studio) — основний варіант.
- **OpenAI Realtime** (`gpt-realtime-2.1`, голоси marin/cedar) — платна опція, якщо на сервері є `OPENAI_API_KEY`.
- **Резервний режим** — Android SpeechRecognizer + TTS, вмикається сам, якщо живий голос недоступний.

Справжні ключі API лежать тільки на сервері (Render). У APK їх немає; телефон отримує одноразовий токен.

## Налаштування

1. На Render у сервісі `sofia-ai-backend` → Environment має бути `GEMINI_API_KEY`
   (безкоштовно: https://aistudio.google.com/apikey). Для OpenAI — `OPENAI_API_KEY` (необов'язково).
2. Після злиття змін Render сам оновить сервер.
3. У застосунку: Налаштування → Голос → «Голосовий режим: Живий», обери голос.

Необов'язкові змінні сервера: `GEMINI_LIVE_MODEL` (типово `gemini-3.8-live`), `REALTIME_MODEL`,
`REALTIME_MODEL_FAST`, `LIVE_ENABLED=false` (вимкнути живий голос).

## Файли

- `backend/server.js` — `POST /v1/live/session`
- `android/.../voice/live/LiveVoiceController.kt` — дзвінок, перебивання, відновлення з'єднання, збереження в Room
- `android/.../voice/live/LiveProtocol.kt` — формат повідомлень Gemini Live / OpenAI Realtime
- `android/.../voice/live/LiveAudio.kt` — мікрофон (ехоподавлення) і динамік
- `android/.../voice/live/CallAudio.kt` — режим дзвінка, гучномовець / навушники
- `android/.../ui/voice/VoiceScreen.kt` — екран: велика кнопка, хвиля голосу, статуси, текст розмови
