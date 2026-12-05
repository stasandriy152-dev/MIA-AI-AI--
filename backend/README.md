# Mia AI — backend

Невеликий захищений проксі-сервер (Node.js ≥ 20.12, **без залежностей**), сумісний з OpenAI API.
Ключ провайдера мовної моделі зберігається **лише тут**, у змінних середовища. Застосунок
знає тільки окремий `APP_ACCESS_TOKEN`, який можна будь-коли змінити.

| Endpoint | Опис |
|---|---|
| `GET /health` | перевірка, що сервер живий (без авторизації) |
| `GET /v1/models` | дозволені моделі (з авторизацією) |
| `POST /v1/chat/completions` | чат, підтримує стрімінг SSE |
| `POST /v1/audio/speech` | хмарний синтез голосу (OpenAI TTS), повертає mp3 |
| `POST /v1/live/session` | одноразовий токен для живого голосу: Gemini Live (безкоштовно) або OpenAI Realtime — див. `docs/LIVE_VOICE.md` |

Захист: порівняння токена за сталий час, обмеження частоти запитів на IP, ліміт розміру тіла,
білий список полів запиту, обмеження `max_tokens`, білий список моделей (`ALLOWED_MODELS`).
Вміст повідомлень **не логується і не зберігається**.

## Розгорнути на Render з телефона

[![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https://github.com/stasandriy152-dev/MIA-AI-AI--)

1. Натисни кнопку вище й увійди в Render через GitHub.
2. Встав безкоштовний ключ Gemini (aistudio.google.com → **Get API key**; підходять і нові ключі `AQ.…`, і старі `AIza…`) у поле `GEMINI_API_KEY`, поле `OPENAI_API_KEY` можна лишити порожнім, і натисни **Deploy Blueprint**.
3. Коли сервіс стане **Live**, скопіюй його адресу (`https://….onrender.com`).
4. У сервісі відкрий **Environment** і скопіюй значення `APP_ACCESS_TOKEN`.
5. У застосунку впиши адресу й токен і натисни «Зберегти та перевірити».

Безкоштовний план «засинає» після 15 хв без запитів, тож перша відповідь після паузи може йти до хвилини.

## Запуск

```bash
cp .env.example .env      # заповни GEMINI_API_KEY (або OPENAI_API_KEY) та APP_ACCESS_TOKEN
npm start                 # або: docker compose up -d
npm test                  # 11 автотестів
```

Згенерувати токен: `node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"`

Інші OpenAI-compatible провайдери: зміни `OPENAI_BASE_URL` і `DEFAULT_MODEL`, наприклад
`https://openrouter.ai/api/v1` чи `https://api.groq.com/openai/v1`.
