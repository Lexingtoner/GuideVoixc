# GuideVoice — Техническое задание и проектная документация

> Мобильное приложение Android для помощи слепым и слабовидящим людям  
> Стек: Kotlin, Coroutines, Flow, Room, Hilt/Dagger, Retrofit  
> Версия документа: 1.0 | Дата: 2026-06-13

---

## 1. Скоуп и ограничения

### 1.1 Что можно сделать локально (без сети)

| Возможность | Технология | Ограничения |
|---|---|---|
| Обнаружение препятствий | ML Kit Object Detection / TFLite (MobileNet SSD) | 15–25 FPS на устройствах 2022+; на старых — 5–10 FPS |
| OCR (базовый) | ML Kit Text Recognition (on-device) | Латиница + кириллица; сложные шрифты/маленький текст — снижение точности |
| TTS (озвучка) | Android TTS API (Samsung TTS / Google TTS) | Зависит от установленного движка; оффлайн-голоса существуют для EN/RU |
| Определение местоположения | Fused Location Provider (GPS + Wi-Fi + сенсоры) | Точность 3–15 м на улице; внутри помещений — 15–50 м |
| Экстренный вызов | Стандартный Intent `ACTION_CALL` | Работает без сети; SMS отправится при появлении связи |
| Локальное распознавание объектов | TFLite image labeling | ~1000 классов ImageNet; не покрывает специфические сценарии |
| Детекция краёв / глубина | MiDaS (TFLite) для оценки расстояния | Тяжёлая модель (~40 МБ); инференс 300–800 мс на Pixel 6 |

### 1.2 Что требует сети

| Возможность | Провайдер | Offline-фолбэк |
|---|---|---|
| Навигация по картам (маршрут) | Mapbox Navigation SDK | Кэш последнего маршрута; ручной режим |
| AI-описание сцены (LLM) | OpenAI Vision API / Gemini | Фолбэк на локальный image labeling |
| Расширенный OCR (перевод, контекст) | Cloud Vision API | Локальный ML Kit OCR |
| Отправка геолокации контактам | Firebase Realtime DB | SMS (когда появится сеть) |
| Обратная связь / аналитика | Firebase Crashlytics | Локальный лог + отправка при рестарте |

### 1.3 Ограничения по вычислительным ресурсам и latency

```
┌─────────────────────────────┬──────────────┬─────────────────┐
│ Операция                    │ Целевая      │ Макс. допустимая│
│                             │ latency      │ latency         │
├─────────────────────────────┼──────────────┼─────────────────┤
│ Детекция препятствия (TTS)  │ < 500 мс     │ 1000 мс         │
│ OCR → озвучка текста        │ < 1500 мс    │ 3000 мс         │
│ AI-описание сцены (сеть)    │ < 3000 мс    │ 8000 мс         │
│ Голосовая навигация (шаг)   │ < 1000 мс    │ 2000 мс         │
│ Экстренный вызов            │ < 500 мс     │ 1000 мс         │
│ Обновление геопозиции       │ 1–5 сек      │ 10 сек          │
└─────────────────────────────┴──────────────┴─────────────────┘
```

**Стратегия управления нагрузкой:**
- Камера: понижение разрешения до 640×480 при inference; полное разрешение только для OCR-запроса по требованию
- ML inference: throttle на уровне 2–4 кадра/сек для детекции; burst-режим для OCR
- Сеть: debounce 2 сек на AI-запросы; кэширование последних N результатов

### 1.4 Требования к приватности

**Хранится локально (SQLite/Room):**
- Настройки приложения (TTS, предпочтения)
- Профили близких контактов (имя, телефон, Firebase UID)
- История экстренных отправок (время, координаты — без фото/аудио)
- Кэш последних OCR-результатов (опционально, по желанию пользователя)

**Отправляется на сервер (только при явном согласии):**
- Геолокация → Firebase Realtime DB (для шеринга с близкими)
- Кадры камеры → Cloud API (для AI-описания; обработка, не хранение)
- Crashlytics-отчёты (обезличенные)

**Механизмы контроля:**
- Онбординг с объяснением каждого разрешения и переключателем
- Настройки → Приватность: отдельные тогглы для:
  - «Отправлять фото для AI-описания» (выкл → только локальный ML)
  - «Хранить историю OCR» (выкл → данные удаляются)
  - «Аналитика и краши» (выкл → ничего не отправляется)
- Кнопка «Удалить все мои данные» → полная очистка Room + Firebase
- Камера НЕ записывает видео; кадры обрабатываются в памяти и не сохраняются на диск

---

## 2. Архитектура приложения

### 2.1 Общий подход: Clean Architecture + MVVM

```
┌─────────────────────────────────────────────────────────┐
│                    PRESENTATION                         │
│  Compose UI ← ViewModel (StateFlow/SharedFlow)          │
│  Fragments/Activities (только навигация + DI)           │
├─────────────────────────────────────────────────────────┤
│                      DOMAIN                             │
│  Use Cases (чистая логика, нет Android-зависимостей)    │
│  Models / Entity                                        │
│  Repository Interfaces                                  │
├─────────────────────────────────────────────────────────┤
│                       DATA                              │
│  Repository Implementations                             │
│  Local Sources: Room DAO, DataStore, ML Kit wrappers    │
│  Remote Sources: Retrofit, Firebase, Mapbox              │
│  Mappers (Data ↔ Domain)                                │
└─────────────────────────────────────────────────────────┘
```

### 2.2 Модульная структура (Gradle modules)

```
:app                          — точка входа, DI-граф, навигация
:core:common                  — утилиты, extension-функции, Dispatchers
:core:ui                      — общие Compose-компоненты, тема
:core:database                — Room, миграции, DAO
:core:network                 — Retrofit, OkHttp interceptors
:core:ml                      — ML Kit wrappers, TFLite runners
:core:location                — Fused Location, geofencing
:core:tts                     — TTS engine wrapper, очередь фраз
:feature:obstacles            — модуль детекции препятствий
:feature:navigation           — модуль навигации с картами
:feature:ocr                  — модуль OCR + чтение табличек
:feature:emergency            — экстренный вызов
:feature:sharing              — шеринг геолокации
:feature:ai-vision            — AI-описание сцены
:feature:settings             — настройки, приватность
```

### 2.3 Интерфейсы репозиториев (Domain слой)

```kotlin
// ── Модуль A: Голосовое сопровождение ──
interface TtsRepository {
    val ttsState: Flow<TtsState>
    suspend fun speak(text: String, priority: SpeechPriority)
    suspend fun stop()
    suspend fun setRate(rate: Float)
    suspend fun setVolume(volume: Float)
    suspend fun enqueueUtterance(utterance: Utterance)
}

// ── Модуль B: Препятствия ──
interface ObstacleRepository {
    fun detectObstacles(image: ImageProxy): Flow<List<DetectedObstacle>>
    fun getObstacleStream(): Flow<ObstacleEvent>
    suspend fun setSensitivity(level: SensitivityLevel)
}

// ── Модуль C: Геолокация ──
interface LocationRepository {
    fun getLocationUpdates(intervalMs: Long): Flow<UserLocation>
    suspend fun getLastKnownLocation(): UserLocation?
    fun getHeadingUpdates(): Flow<Float>
}

// ── Модуль D: Навигация ──
interface NavigationRepository {
    suspend fun planRoute(origin: LatLng, destination: LatLng): Route
    fun getNavigationSteps(route: Route): Flow<NavigationStep>
    fun getDeviationAlerts(route: Route): Flow<DeviationEvent>
    suspend fun cancelNavigation()
}

// ── Модуль E: Экстренный вызов ──
interface EmergencyRepository {
    suspend fun triggerEmergency(location: UserLocation): EmergencyResult
    suspend fun sendSmsToContacts(contacts: List<EmergencyContact>, message: String)
    suspend fun callEmergency()
    fun getEmergencyState(): Flow<EmergencyState>
}

// ── Модуль F: Шеринг местоположения ──
interface LocationSharingRepository {
    suspend fun startSharing(mode: SharingMode): SharingSession
    suspend fun stopSharing(sessionId: String)
    fun getActiveSession(): Flow<SharingSession?>
    fun getSharedLocationUpdates(contactId: String): Flow<SharedLocation>
}

// ── Модуль G: AI-функции ──
interface AiVisionRepository {
    suspend fun describeScene(image: ByteArray): SceneDescription
    suspend fun recognizeText(image: ByteArray, language: String): OcrResult
    fun getLastDescriptions(): Flow<List<SceneDescription>>
}

// ── Общие ──
interface ContactsRepository {
    suspend fun getEmergencyContacts(): List<EmergencyContact>
    suspend fun addContact(contact: EmergencyContact)
    suspend fun removeContact(id: String)
}

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun updateTtsSettings(settings: TtsSettings)
    suspend fun updatePrivacySettings(settings: PrivacySettings)
    suspend fun updateDetectionSettings(settings: DetectionSettings)
}
```

### 2.4 Dependency Graph (Hilt)

```
AppModule
├── binds: TtsRepository → TtsRepositoryImpl
├── binds: ObstacleRepository → ObstacleRepositoryImpl
├── binds: LocationRepository → LocationRepositoryImpl
├── binds: NavigationRepository → MapboxNavigationRepositoryImpl
├── binds: EmergencyRepository → EmergencyRepositoryImpl
├── binds: LocationSharingRepository → FirebaseSharingRepositoryImpl
├── binds: AiVisionRepository → AiVisionRepositoryImpl
├── binds: ContactsRepository → ContactsRepositoryImpl
├── binds: SettingsRepository → SettingsRepositoryImpl
├── provides: TFLite Interpreter (obstacle model)
├── provides: ML Kit TextRecognizer
├── provides: MapboxNavigation instance
├── provides: OkHttpClient (+ auth interceptor)
├── provides: AppDatabase (Room)
└── provides: @IoDispatcher, @MainDispatcher, @DefaultDispatcher
```

---

## 3. Функциональные модули

### Модуль A: Голосовое сопровождение (TTS)

**Архитектура TTS-движка:**

```kotlin
// Обёртка над Android TTS с приоритетной очередью
class TtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    @MainDispatcher private val mainDispatcher: CoroutineDispatcher
) {
    private var tts: TextToSpeech? = null
    private val _state = MutableStateFlow<TtsState>(TtsState.Initializing)
    val state: StateFlow<TtsState> = _state

    // Очередь с приоритетами: EMERGENCY > OBSTACLE > NAVIGATION > INFO
    private val speechQueue = PriorityBlockingQueue<Utterance>(
        11, compareByDescending { it.priority.ordinal }
    )
}
```

**Сценарии озвучки:**

| Приоритет | Сценарий | Пример фразы |
|---|---|---|
| `EMERGENCY` | Экстренный вызов | «Экстренный вызов отправлен. Ожидайте помощь.» |
| `OBSTACLE` | Опасное препятствие | «Препятствие впереди, 2 метра. Остановитесь.» |
| `NAVIGATION` | Навигационная подсказка | «Через 50 метров поверните направо.» |
| `OBSTACLE_INFO` | Неопасное препятствие | «Справа скамейка.» |
| `OCR` | Чтение текста | «Табличка: Выход 200 метров.» |
| `AI_SCENE` | Описание сцены | «Перед вами пешеходный переход. Светофор зелёный.» |
| `STATUS` | Системные статусы | «GPS подключён.» |
| `INFO` | Информационные | «Батарея 20%.» |

**Дедупликация:**
- Хэш последней фразы + TTL 5 сек: если та же фраза появляется повторно в течение 5 сек — пропуск
- Для навигации: дедупликация по `stepId` — один шаг маршрута озвучивается один раз

**Управление параметрами:**
- Скорость: 0.5x – 2.0x (дефолт 1.1x для слабовидящих)
- Громкость: 0.0 – 1.0 (дефолт 1.0; автоматическое повышение при `EMERGENCY`)
- Язык: автовыбор по locale устройства; ручной переключение в настройках

---

### Модуль B: Распознавание препятствий

**Пайплайн обработки:**

```
CameraX Frame (640×480)
       │
       ▼
┌──────────────┐     throttle: 250 мс
│  Pre-process │───► (skip frames if busy)
│  (YUV→RGB)   │
└──────┬───────┘
       │
       ▼
┌──────────────┐     TFLite MobileNet SSD v2
│  Inference   │     или ML Kit Object Detection
│  (< 200 мс)  │
└──────┬───────┘
       │
       ▼
┌──────────────┐     confidence > 0.65
│  Filtering   │──── вычисление расстояния
│  & Scoring   │     (focal length + bbox size heuristic)
└──────┬───────┘
       │
       ▼
┌──────────────┐     Классификация: DANGER / WARNING / INFO
│  Severity    │     + spatial: LEFT / CENTER / RIGHT
│  Classifier  │
└──────┬───────┘
       │
       ▼
  ObstacleEvent → TTS / UI
```

**Формат моделей:**
- Основная: TFLite (`.tflite`), ~6 МБ (MobileNet SSD v2)
- Альтернатива: ML Kit Object Detection (Google Play Services, не требует отдельной модели)
- Фолбэк: если ML Kit недоступен (no GMS) → TFLite модель из assets

**Пороги уверенности:**

| Уровень | Confidence | Действие |
|---|---|---|
| DANGER | ≥ 0.85 | Немедленная TTS-тревога + вибрация |
| WARNING | 0.65 – 0.84 | TTS-предупреждение (debounce 3 сек) |
| INFO | 0.45 – 0.64 | Только визуальный индикатор (опционально) |
| IGNORE | < 0.45 | Отбрасывается |

**Частота обработки кадров:**
- Целевая: 3–4 FPS (inference time ~200–300 мс)
- Throttle: если inference предыдущего кадра не завершён — пропуск
- Ночной режим: если `lux < 10` → переключение на edge detection + TTS «Освещение слабое»

**Оценка расстояния (эвристика):**
```
distance_m ≈ (real_object_height_m × focal_length_px) / bbox_height_px
```
- Для калибровки: средняя высота человека 1.7 м, столба 1.2 м, ступени 0.15 м
- Погрешность: ±30% (приемлемо для предупреждений)

---

### Модуль C: Определение местоположения

**Источники данных:**

| Источник | Приоритет | Точность | Батарея |
|---|---|---|---|
| Fused Location (GPS+WiFi) | 1 | 3–10 м (open sky) | Средний |
| GPS raw | 2 | 5–15 м | Высокий |
| Wi-Fi RTT (API 28+) | 3 | 1–2 м (indoors) | Низкий |
| Cell tower | 4 | 50–300 м | Низкий |

**Ориентация (heading):**
- `SensorManager.getRotationMatrix()` → `TYPE_ROTATION_VECTOR`
- Комбинирование: GPS bearing (при движении > 3 м/с) + магнитный компас (при остановке)
- Калибровка: TTS-подсказка «Поверните телефон для калибровки компаса» при low accuracy

**Геозоны (geofencing):**
- Пользовательские POI: «Мой дом», «Работа», «Магазин»
- Радиус 50–200 м → TTS-уведомление при входе/выходе

---

### Модуль D: Навигация в реальном времени

**Выбор SDK: Mapbox Navigation SDK**

Обоснование:
- **Mapbox** vs Google Maps: Mapbox предоставляет `MapboxNavigation` с нативным turn-by-turn голосовым движком, офлайн-картами, и кастомизируемым routing engine
- Mapbox поддерживает pedestrian routing (пеший маршрут) с учётом тротуаров и пешеходных переходов
- Google Maps SDK не имеет нативного навигационного движка — только UI-компоненты; логику маршрута нужно писать вручную
- Mapbox: ~15 МБ доп. веса; Google: ~5 МБ, но + собственная реализация routing
- **Итог: Mapbox** — полный навигационный SDK с голосовыми инструкциями из коробки

**Поток навигации:**

```
UserVoiceCommand ("Иди на работу")
       │
       ▼
  NLU: resolve destination
       │
       ▼
  MapboxRouteOptions → planRoute()
       │
       ▼
  Route (list of NavigationSteps)
       │
       ▼
┌──────────────────────────────────────────┐
│  LocationUpdates × RouteProgressObserver │
│       │                                  │
│       ▼                                  │
│  ┌─────────────┐    ┌────────────────┐   │
│  │ Step updated │    │ Deviation > 30m│   │
│  │ → TTS prompt │    │ → Reroute      │   │
│  └─────────────┘    └────────────────┘   │
│       │                                  │
│       ▼                                  │
│  ┌─────────────┐                         │
│  │ Arrived     │                         │
│  │ → TTS "done"│                         │
│  └─────────────┘                         │
└──────────────────────────────────────────┘
```

**Голосовые инструкции по шагам:**
- «Через 50 метров поверните направо»
- «Поверните направо на улицу Пушкина»
- «Идите прямо 200 метров»
- «Вы прибыли»
- При отклонении > 30 м от маршрута → пересчёт + «Маршрут обновлён»

**Offline-режим:**
- Кэширование последнего маршрута в Room
- Mapbox offline tiles: загрузка региона по запросу пользователя
- При отсутствии сети → TTS «Навигация офлайн. Используется кэшированный маршрут.»

---

### Модуль E: Экстренный вызов помощи

**Механика активации:**

| Способ | Действие | Подтверждение |
|---|---|---|
| Удержание кнопки питания 3 сек | Стандартный Android SOS | Вибрация + TTS «Экстренный вызов» |
| Голосовая команда «Помогите» | NLU-распознавание | TTS «Отправить экстренный вызов?» |
| Жест: тройное касание экрана | Accessibility gesture | Вибрация |
| Кнопка в UI (крупная, красная) | Tap + hold 2 сек | TTS + вибрация |

**Поток экстренного вызова:**

```
Trigger detected
       │
       ▼
  TTS: «Экстренный режим. Отправляю位置?» (да/нет голосом)
       │ (auto-confirm через 5 сек если нет ответа)
       │
       ▼
  ┌─ Получить location ──► getLastKnownLocation() или GPS
  │
  ├─ Отправить SMS ──► SmsManager.sendTextMessage() (всем EmergencyContact)
  │    текст: "GuideVoice SOS! Моя位置: {lat}, {lng}. {timestamp}"
  │
  ├─ Записать в Room ──► EmergencyLog(timestamp, lat, lng, status)
  │
  ├─ Позвонить ──► Intent(ACTION_CALL, "112") через 10 сек (отменяемый)
  │
  └─ TTS: «Помощь вызвана. Сообщение отправлено {N} контактам.»
```

**Обработка отказов:**

| Ситуация | Действие |
|---|---|
| Нет геопозиции | Отправить SMS «GuideVoice SOS!位置 недоступна. Последнее位置: {last}» |
| Нет сети | SMS через SmsManager (работает без интернета) + очередь: повтор при появлении сети |
| Нет SIM | Звонок 112 (работает без SIM на большинстве устройств) + TTS предупреждение |
| Все контакты недоступны | Только звонок 112 |

---

### Модуль F: Обмен местоположением с близкими

**Режимы шеринга:**

| Режим | Длительность | Триггер остановки |
|---|---|---|
| «Поделиться сейчас» | Ручная остановка | Кнопка / голос «Хватит» |
| «Пока активна навигация» | До конца маршрута | Arrived event |
| «На N минут» | Таймер | Автостоп |

**Канал передачи: Firebase Realtime Database**

Обоснование:
- Firebase RTDB: realtime-синхронизация (latency ~100 мс), встроенные security rules, бесплатный тир (1 ГБ хранение, 10 ГБ/мес трафик)
- Альтернатива (собственный backend): избыточно для MVP; можно мигрировать post-MVP
- Структура данных:

```
/shares/{sessionId}
  ├── ownerUid: String
  ├── contacts: [uid1, uid2]
  ├── location: {lat, lng, accuracy, timestamp}
  ├── isActive: Boolean
  └── expiresAt: Long (null = manual stop)
```

**Security Rules:**
- Читать `/shares/{sessionId}` может только `ownerUid` и пользователи из `contacts`
- Писать location может только `ownerUid`
- Автозачистка: Firebase Cloud Function удаляет записи через 24 часа после `expiresAt`

**UI на стороне получателя:**
- Deep link: `guidevoice://share/{sessionId}` → открывает карту с позицией
- Fallback: SMS с ссылкой на web-страницу (минимальная карта через Mapbox GL JS)

---

### Модуль G: AI-функции

**G1. Описание окружающих объектов:**

```
Camera Frame (high-res 1920×1080, по запросу)
       │
       ▼
  ┌─────────────────────────┐
  │ Network available?      │
  │                         │
  │ YES → Cloud Vision API  │──► Gemini Pro Vision / GPT-4o
  │       (image → JSON     │    Prompt: "Describe this scene for a blind person.
  │        description)     │     Focus on obstacles, signs, people, and navigation
  │                         │     cues. Be concise."
  │ NO  → Local ML Kit      │
  │       Image Labeling    │──► List<Label> → шаблон: "I see {label1}, {label2}"
  └─────────────────────────┘
       │
       ▼
  TTS: озвучка описания
```

**Когда срабатывает:**
- По голосовой команде «Опиши что вокруг»
- Автоматически: при остановке > 3 секунд (debounce) + смена heading > 30°
- По двойному тапу на кнопку в UI

**G2. OCR для чтения табличек:**

```
Camera Frame (1920×1080, по запросу)
       │
       ▼
  ML Kit Text Recognition (on-device)
       │
       ▼
  TextBlock → фильтрация:
  - min 3 символа
  - confidence > 0.7
  - language detection (RU/EN/auto)
       │
       ▼
  Пост-обработка:
  - Удаление дубликатов (fuzzy match, Levenshtein < 2)
  - Сортировка: top-to-bottom, left-to-right
  - Объединение строк в блоки
       │
       ▼
  TTS: чтение текста по блокам
```

**Качество и язык:**
- Автоопределение языка через ML Kit Language Identification
- При низком confidence < 0.7 → TTS «Текст нечёткий, попробуйте поднести ближе»
- Поддержка: RU, EN (латиница/кириллица)
- Обработка наклона: предварительная коррекция через `InputImage.fromMediaImage` с rotation

---

## 4. Асинхронность и реактивность

### 4.1 Потоки данных по модулям

```
┌─────────────────────────────────────────────────────────────────────┐
│                        DATA FLOW DIAGRAM                           │
│                                                                     │
│  CameraX ─── frames ──┬──► ObstacleDetector ──► ObstacleEvents     │
│       │                │         (TFLite)          │                │
│       │                │                            ▼                │
│       │                └──► TextRecognizer ──► OcrResults           │
│       │                │         (ML Kit)           │                │
│       │                │                            ▼                │
│       │                └──► AiVisionApi ────► SceneDescriptions     │
│       │                     (Cloud)                │                │
│       │                                            ▼                │
│  Location ── updates ──┬──► NavigationEngine ──► NavSteps          │
│  (Fused)               │   (Mapbox)               │                │
│                        │                            ▼                │
│                        └──► SharingService ──► Firebase RTDB       │
│                        │                                            │
│                        └──► EmergencyService                       │
│                                                                     │
│  All events ──────────────► TtsQueue ──► Android TTS Engine        │
│                                                                     │
│  All UI states ────────────► ViewModels ──► Compose UI             │
└─────────────────────────────────────────────────────────────────────┘
```

### 4.2 Типы потоков

| Поток | Тип | Обоснование |
|---|---|---|
| UI-состояние экрана | `StateFlow<UiState>` | Последнее значение всегда актуально; UI подписывается |
| События навигации (TTS) | `SharedFlow<NavEvent>` | Множественные подписчики; replay=0 (события одноразовые) |
| Кадры камеры | `callbackFlow<ImageProxy>` | Bridge из CameraX callback API |
| Obstacle events | `SharedFlow<ObstacleEvent>` | replay=1 (последний для новых подписчиков) |
| Location updates | `callbackFlow<Location>` | Bridge из LocationCallback |
| Emergency state | `StateFlow<EmergencyState>` | UI должен видеть актуальное состояние |
| Sharing session | `StateFlow<SharingSession?>` | Nullable — может не быть активной сессии |
| OCR results | `SharedFlow<OcrResult>` | replay=1 для последнего результата |
| TTS queue | `Channel<Utterance>(CONFLATED)` | Буфер с перезаписью для дедупликации |

### 4.3 Примеры корректного использования

**Debounce для AI-описания сцены:**

```kotlin
fun sceneDescriptionStream(): Flow<SceneDescription> =
    locationUpdates
        .filter { it.speed < 1.0f } // только когда стоим
        .debounce(3_000) // 3 секунды неподвижности
        .mapLatest { location ->
            val image = captureHighResFrame()
            aiVisionRepository.describeScene(image)
        }
        .distinctUntilChangedBy { it.summaryHash }
```

**Throttle для детекции препятствий:**

```kotlin
fun obstacleDetectionStream(): Flow<List<DetectedObstacle>> =
    cameraFrames
        .conflate() // пропускаем кадры если inference не успевает
        .throttleLatest(250) // не чаще 4 FPS
        .mapLatest { frame ->
            obstacleRepository.detectObstacles(frame).first()
        }
        .filter { it.isNotEmpty() }
```

**Backpressure для камеры:**

```kotlin
fun cameraFrameFlow(): Flow<ImageProxy> = callbackFlow {
    val analyzer = ImageAnalysis.Analyzer { imageProxy ->
        trySend(imageProxy).onFailure {
            imageProxy.close() // закрываем если буфер полон
        }
    }
    imageAnalysis.setAnalyzer(executor, analyzer)
    awaitClose { imageAnalysis.clearAnalyzer() }
}
```

**SupervisorScope для параллельной обработки:**

```kotlin
class ObstacleViewModel @Inject constructor(
    private val obstacleUseCase: DetectObstaclesUseCase,
    private val locationUseCase: GetLocationUseCase,
    private val ttsUseCase: SpeakUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow(ObstacleUiState())
    val uiState: StateFlow<ObstacleUiState> = _uiState

    init {
        viewModelScope.launch {
            supervisorScope {
                // Параллельные потоки — ошибка одного не отменяет другие
                launch { observeObstacles() }
                launch { observeLocation() }
                launch { observeTtsState() }
            }
        }
    }

    private suspend fun observeObstacles() {
        obstacleUseCase()
            .catch { e -> _uiState.update { it.copy(error = e.toUserMessage()) } }
            .collect { obstacles ->
                _uiState.update { it.copy(obstacles = obstacles) }
                obstacles.firstOrNull { it.severity == Severity.DANGER }?.let {
                    ttsUseCase.speak(it.toWarningText(), SpeechPriority.OBSTACLE)
                }
            }
    }
}
```

**Cancellation:**

```kotlin
// Навигация — отмена при выходе с экрана
class NavigationViewModel : ViewModel() {
    private var navigationJob: Job? = null

    fun startNavigation(route: Route) {
        navigationJob?.cancel() // отменяем предыдущий маршрут
        navigationJob = viewModelScope.launch {
            navigationRepository.getNavigationSteps(route)
                .collect { step ->
                    _uiState.update { it.copy(currentStep = step) }
                    if (step.isManeuver) {
                        ttsUseCase.speak(step.instruction, SpeechPriority.NAVIGATION)
                    }
                }
        }
    }

    fun stopNavigation() {
        navigationJob?.cancel()
        viewModelScope.launch { navigationRepository.cancelNavigation() }
    }
}
```

---

## 5. База данных (Room)

### 5.1 Схема таблиц

```sql
-- Таблица экстренных контактов
CREATE TABLE emergency_contacts (
    id          TEXT PRIMARY KEY,          -- UUID
    name        TEXT NOT NULL,
    phone       TEXT NOT NULL,
    firebase_uid TEXT,                     -- для RTDB-шеринга
    is_active   INTEGER NOT NULL DEFAULT 1,
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);

-- История экстренных отправок (без чувствительных деталей)
CREATE TABLE emergency_log (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    triggered_at INTEGER NOT NULL,         -- timestamp
    latitude    REAL,                      -- nullable если位置 unavailable
    longitude   REAL,
    contacts_count INTEGER NOT NULL,       -- сколько контактов получили SMS
    call_made   INTEGER NOT NULL DEFAULT 0,-- boolean: звонок в 112
    sms_sent    INTEGER NOT NULL DEFAULT 0,
    status      TEXT NOT NULL              -- 'sent' | 'partial' | 'failed'
);

-- Настройки TTS
CREATE TABLE tts_settings (
    id          INTEGER PRIMARY KEY CHECK (id = 1), -- singleton
    rate        REAL NOT NULL DEFAULT 1.1,
    volume      REAL NOT NULL DEFAULT 1.0,
    language    TEXT NOT NULL DEFAULT 'ru-RU',
    pitch       REAL NOT NULL DEFAULT 1.0,
    updated_at  INTEGER NOT NULL
);

-- Настройки детекции препятствий
CREATE TABLE detection_settings (
    id          INTEGER PRIMARY KEY CHECK (id = 1), -- singleton
    sensitivity TEXT NOT NULL DEFAULT 'medium',     -- 'low'|'medium'|'high'
    min_confidence REAL NOT NULL DEFAULT 0.65,
    frame_rate_limit INTEGER NOT NULL DEFAULT 4,    -- FPS
    night_mode_enabled INTEGER NOT NULL DEFAULT 1,
    updated_at  INTEGER NOT NULL
);

-- Настройки приватности
CREATE TABLE privacy_settings (
    id          INTEGER PRIMARY KEY CHECK (id = 1), -- singleton
    cloud_ai_enabled   INTEGER NOT NULL DEFAULT 1,
    ocr_history_enabled INTEGER NOT NULL DEFAULT 0,
    analytics_enabled  INTEGER NOT NULL DEFAULT 1,
    crash_reporting    INTEGER NOT NULL DEFAULT 1,
    updated_at  INTEGER NOT NULL
);

-- Геозоны пользователя (POI)
CREATE TABLE user_geofences (
    id          TEXT PRIMARY KEY,          -- UUID
    name        TEXT NOT NULL,             -- "Дом", "Работа"
    latitude    REAL NOT NULL,
    longitude   REAL NOT NULL,
    radius_m    REAL NOT NULL DEFAULT 100,
    is_active   INTEGER NOT NULL DEFAULT 1,
    notify_on_enter INTEGER NOT NULL DEFAULT 1,
    notify_on_exit  INTEGER NOT NULL DEFAULT 0,
    created_at  INTEGER NOT NULL
);

-- История OCR (опционально, по настройке приватности)
CREATE TABLE ocr_history (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    recognized_text TEXT NOT NULL,
    language    TEXT,
    confidence  REAL,
    captured_at INTEGER NOT NULL,
    latitude    REAL,
    longitude   REAL
);

-- Активные сессии шеринга
CREATE TABLE sharing_sessions (
    id          TEXT PRIMARY KEY,          -- UUID = RTDB sessionId
    mode        TEXT NOT NULL,             -- 'now'|'navigation'|'timed'
    started_at  INTEGER NOT NULL,
    expires_at  INTEGER,                   -- nullable = manual stop
    is_active   INTEGER NOT NULL DEFAULT 1,
    contacts_json TEXT NOT NULL             -- JSON array of UIDs
);

-- Кэш навигационных маршрутов (для offline)
CREATE TABLE cached_routes (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    origin_lat  REAL NOT NULL,
    origin_lng  REAL NOT NULL,
    dest_lat    REAL NOT NULL,
    dest_lng    REAL NOT NULL,
    route_json  TEXT NOT NULL,             -- serialized Route object
    cached_at   INTEGER NOT NULL,
    expires_at  INTEGER NOT NULL
);
```

### 5.2 DAO-интерфейсы (ключевые)

```kotlin
@Dao
interface EmergencyContactDao {
    @Query("SELECT * FROM emergency_contacts WHERE is_active = 1 ORDER BY name")
    fun observeAll(): Flow<List<EmergencyContactEntity>>

    @Query("SELECT * FROM emergency_contacts WHERE is_active = 1")
    suspend fun getAll(): List<EmergencyContactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(contact: EmergencyContactEntity)

    @Delete
    suspend fun delete(contact: EmergencyContactEntity)

    @Query("UPDATE emergency_contacts SET is_active = 0 WHERE id = :id")
    suspend fun deactivate(id: String)
}

@Dao
interface EmergencyLogDao {
    @Query("SELECT * FROM emergency_log ORDER BY triggered_at DESC LIMIT 50")
    fun observeRecent(): Flow<List<EmergencyLogEntity>>

    @Insert
    suspend fun insert(log: EmergencyLogEntity): Long
}

@Dao
interface TtsSettingsDao {
    @Query("SELECT * FROM tts_settings WHERE id = 1")
    fun observe(): Flow<TtsSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: TtsSettingsEntity)
}
```

### 5.3 Миграции

| Версия | Изменения |
|---|---|
| 1 → 2 | Добавлена таблица `user_geofences` |
| 2 → 3 | Добавлена таблица `sharing_sessions` |
| 3 → 4 | Добавлена таблица `cached_routes`; колонка `firebase_uid` в `emergency_contacts` |
| 4 → 5 | Добавлена таблица `ocr_history` (опциональная) |

Миграции через `AutoMigration` где возможно; сложные — через `Migration(start, end)` с SQL.

---

## 6. Интерфейсы и UI-представление

### 6.1 Экраны приложения

**Экран 1: Главный экран (Dashboard)**

```
┌─────────────────────────────┐
│  GuideVoice                 │
│                             │
│  ┌─────────────────────┐    │
│  │   [Статус системы]   │    │
│  │   GPS: ✓  Сеть: ✓   │    │
│  │   Батарея: 72%       │    │
│  └─────────────────────┘    │
│                             │
│  ┌─────────────────────┐    │
│  │                     │    │
│  │   [ОПИСАТЬ СЦЕНУ]   │    │  ← крупная кнопка
│  │                     │    │
│  └─────────────────────┘    │
│                             │
│  ┌──────────┐ ┌──────────┐ │
│  │ НАВИГА-  │ │ ЧИТАТЬ   │ │
│  │ ЦИЯ     │ │ ТЕКСТ    │ │
│  └──────────┘ └──────────┘ │
│                             │
│  ┌──────────┐ ┌──────────┐ │
│  │ ПРЕПЯТ-  │ │ ПОДЕЛИТЬ-│ │
│  │ СТВИЯ    │ │ СЯ       │ │
│  └──────────┘ └──────────┘ │
│                             │
│  ┌─────────────────────┐    │
│  │ [ЭКСТРЕННЫЙ ВЫЗОВ]  │    │  ← красная кнопка внизу
│  └─────────────────────┘    │
└─────────────────────────────┘
```

Состояния:
- `loading`: инициализация GPS/ML моделей → прогресс-бар + TTS «Загрузка…»
- `active`: все системы готовы → зелёный индикатор
- `error`: GPS недоступен / ML не загрузился → TTS-предупреждение + кнопка «Повторить»

**Экран 2: Навигация**

```
┌─────────────────────────────┐
│  ← Назад                   │
│                             │
│  ┌─────────────────────┐    │
│  │  Маршрут: Центр →    │    │
│  │  ул. Пушкина, 10     │    │
│  │  ~15 мин, 1.2 км     │    │
│  └─────────────────────┘    │
│                             │
│  ┌─────────────────────┐    │
│  │  [Карта с маршрутом] │    │  ← MapboxMapView
│  │  ●━━━━━━━━━━○        │    │
│  └─────────────────────┘    │
│                             │
│  ┌─────────────────────┐    │
│  │ ▶ Через 50м направо  │    │  ← текущий шаг
│  │   на ул. Пушкина     │    │
│  └─────────────────────┘    │
│                             │
│  ┌─────────────────────┐    │
│  │   [СТОП]             │    │
│  └─────────────────────┘    │
└─────────────────────────────┘
```

**Экран 3: Детекция препятствий (режим камеры)**

```
┌─────────────────────────────┐
│  ← Назад                   │
│                             │
│  ┌─────────────────────┐    │
│  │                     │    │
│  │   [Preview камеры]   │    │  ← CameraX PreviewView
│  │                     │    │
│  │   ┌───┐             │    │
│  │   │ ⚠ │ Стул 1.5м  │    │  ← bbox overlay
│  │   └───┘             │    │
│  │                     │    │
│  └─────────────────────┘    │
│                             │
│  Чувствительность: ■■■□□    │
│  FPS: 3.2    Объектов: 2    │
│                             │
│  ┌─────────────────────┐    │
│  │  [ПАУЗА]             │    │
│  └─────────────────────┘    │
└─────────────────────────────┘
```

**Экран 4: OCR (Чтение текста)**

```
┌─────────────────────────────┐
│  ← Назад                   │
│                             │
│  ┌─────────────────────┐    │
│  │                     │    │
│  │   [Preview камеры]   │    │
│  │                     │    │
│  │   Распознано: 3 блока│    │
│  │                     │    │
│  └─────────────────────┘    │
│                             │
│  ┌─────────────────────┐    │
│  │ Результат:           │    │
│  │ «Выход аварийный     │    │
│  │  Расстояние 200м»    │    │
│  └─────────────────────┘    │
│                             │
│  ┌──────────┐ ┌──────────┐ │
│  │ [ЧИТАТЬ  │ │ [ПОВТОР] │ │
│  │  ВСЛУХ]  │ │          │ │
│  └──────────┘ └──────────┘ │
│                             │
│  Язык: RU ▼                 │
└─────────────────────────────┘
```

**Экран 5: Настройки**

```
┌─────────────────────────────┐
│  Настройки                  │
│                             │
│  ── Голос ──                │
│  Скорость речи   [1.1x  ▼] │
│  Громкость       [■■■■■ ]  │
│  Язык            [Русский▼]│
│                             │
│  ── Детекция ──             │
│  Чувствительность [Высокая▼]│
│  Ночной режим     [✓]      │
│                             │
│  ── Навигация ──            │
│  Автоповорот      [✓]      │
│  Офлайн-карты     [Загр.▼] │
│                             │
│  ── Приватность ──          │
│  AI через облако  [✓]      │
│  История OCR      [  ]     │
│  Аналитика        [✓]      │
│  [Удалить все данные]      │
│                             │
│  ── Близкие ──              │
│  Экстренные контакты (3) → │
│  Геозоны (2) →              │
│                             │
│  ── О приложении ──         │
│  Версия 1.0.0              │
│  Обратная связь →           │
└─────────────────────────────┘
```

**Экран 6: Управление контактами** (подраздел Настроек)

- Список контактов с именем, телефоном, иконкой
- Кнопка «Добавить контакт» → выбор из телефонной книги
- Swipe-to-delete
- Порядок приоритета (кому звонить первым)

**Экран 7: Экстренный вызов (оверлей)**

- Полноэкранный красный оверлей
- Крупная кнопка «ОТМЕНИТЬ» (hold 3 сек)
- Обратный отсчёт: «Вызов через 5… 4… 3…»
- Статус: «SMS отправлены», «Звонок в 112…»

### 6.2 Элементы доступности

**TalkBack-совместимость:**
- Все элементы с `contentDescription`
- Кнопки: `android:contentDescription="Начать навигацию"` + `stateDescription` для состояния
- Кастомные View: `semantics { this.contentDescription = "Препятствие впереди: стул, 1.5 метра" }` (Compose)
- Навигация: `Role.Button`, `Role.Image` для корректного порядка чтения

**Крупные кнопки:**
- Минимальный размер touch target: 56×56 dp (Material Design accessibility)
- Кнопка экстренного вызова: 80×80 dp, на красном фоне
- Отступы между кнопками: ≥ 16 dp

**Цветовые контрасты:**
- Контраст текста к фону: ≥ 4.5:1 (WCAG AA)
- Цветовая схема: тёмная тема по умолчанию (высокий контраст)
- Предупреждения: красный (#FF0000) на чёрном (#000000) — контраст 14:1
- Иконки: stroke ≥ 2dp, без тонких линий

**Дополнительно:**
- Все TTS-опции дублируются визуально (для слабовидящих, не полностью слепых)
- Поддержка увеличенного шрифта системы (sp-единицы)
- Навигация жестами: swipe для переключения между секциями

---

## 7. Выходные артефакты

### 7.1 Диаграмма компонентов и потоков

```
┌─────────────────────────────────────────────────────────────────────────┐
│                              :app                                       │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐                  │
│  │ MainActivity  │  │  AppGraph    │  │ Navigation   │                  │
│  │ (Compose Host)│  │  (Hilt)     │  │ (NavHost)    │                  │
│  └──────┬───────┘  └──────┬───────┘  └──────┬───────┘                  │
└─────────┼─────────────────┼─────────────────┼──────────────────────────┘
          │                 │                 │
┌─────────▼─────────────────▼─────────────────▼──────────────────────────┐
│                         FEATURE MODULES                                 │
│                                                                         │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐ ┌────────────┐          │
│  │ obstacles  │ │ navigation │ │   ocr      │ │ emergency  │          │
│  │            │ │            │ │            │ │            │          │
│  │ ObstacleVM │ │ NavVM      │ │ OcrVM      │ │ EmergVM    │          │
│  │ ObstacleUI │ │ NavUI      │ │ OcrUI      │ │ EmergUI    │          │
│  └─────┬──────┘ └─────┬──────┘ └─────┬──────┘ └─────┬──────┘          │
│        │              │              │              │                   │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐                          │
│  │ sharing    │ │ ai-vision  │ │ settings   │                          │
│  │            │ │            │ │            │                          │
│  │ SharingVM  │ │ AiVisionVM │ │ SettingsVM │                          │
│  │ SharingUI  │ │ AiVisionUI │ │ SettingsUI │                          │
│  └─────┬──────┘ └─────┬──────┘ └─────┬──────┘                          │
└────────┼──────────────┼──────────────┼─────────────────────────────────┘
         │              │              │
┌────────▼──────────────▼──────────────▼─────────────────────────────────┐
│                          CORE MODULES                                   │
│                                                                         │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐ ┌────────────┐          │
│  │   :core:   │ │   :core:   │ │   :core:   │ │   :core:   │          │
│  │   ml       │ │  location  │ │    tts     │ │  database  │          │
│  │            │ │            │ │            │ │            │          │
│  │ TFLite     │ │ FusedLoc   │ │ TtsEngine  │ │ AppDB      │          │
│  │ MLKitOCR   │ │ Compass    │ │ TtsQueue   │ │ DAOs       │          │
│  │ MLKitObj   │ │ Geofence   │ │            │ │ Entities   │          │
│  └────────────┘ └────────────┘ └────────────┘ └────────────┘          │
│                                                                         │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐                          │
│  │   :core:   │ │   :core:   │ │   :core:   │                          │
│  │  network   │ │   common   │ │    ui      │                          │
│  │            │ │            │ │            │                          │
│  │ Retrofit   │ │ Dispatchers│ │ Theme      │                          │
│  │ OkHttp     │ │ Extensions │ │ Components │                          │
│  │ Firebase   │ │ Mappers    │ │ Accessibility│                         │
│  └────────────┘ └────────────┘ └────────────┘                          │
└─────────────────────────────────────────────────────────────────────────┘
```

### 7.2 Структура папок проекта

```
GuideVoice/
├── app/
│   └── src/main/
│       ├── java/com/guidevoice/app/
│       │   ├── GuideVoiceApp.kt              # Application class
│       │   ├── MainActivity.kt               # Single Activity
│       │   ├── di/
│       │   │   ├── AppModule.kt
│       │   │   ├── DatabaseModule.kt
│       │   │   └── NetworkModule.kt
│       │   └── navigation/
│       │       ├── AppNavHost.kt
│       │       └── Routes.kt
│       ├── res/
│       └── AndroidManifest.xml
│
├── core/
│   ├── common/
│   │   └── src/main/java/com/guidevoice/core/common/
│   │       ├── di/
│   │       │   └── DispatchersModule.kt
│   │       ├── extensions/
│   │       │   ├── FlowExtensions.kt
│   │       │   └── ContextExtensions.kt
│   │       └── model/
│   │           ├── UserLocation.kt
│   │           ├── AppError.kt
│   │           └── Resource.kt
│   │
│   ├── ui/
│   │   └── src/main/java/com/guidevoice/core/ui/
│   │       ├── theme/
│   │       │   ├── Theme.kt
│   │       │   ├── Color.kt
│   │       │   └── Type.kt
│   │       ├── components/
│   │       │   ├── LargeButton.kt
│   │       │   ├── StatusIndicator.kt
│   │       │   └── ObstacleOverlay.kt
│   │       └── accessibility/
│   │           └── SemanticsExtensions.kt
│   │
│   ├── database/
│   │   └── src/main/java/com/guidevoice/core/database/
│   │       ├── AppDatabase.kt
│   │       ├── dao/
│   │       │   ├── EmergencyContactDao.kt
│   │       │   ├── EmergencyLogDao.kt
│   │       │   ├── TtsSettingsDao.kt
│   │       │   ├── DetectionSettingsDao.kt
│   │       │   ├── PrivacySettingsDao.kt
│   │       │   ├── UserGeofenceDao.kt
│   │       │   ├── OcrHistoryDao.kt
│   │       │   ├── SharingSessionDao.kt
│   │       │   └── CachedRouteDao.kt
│   │       ├── entity/
│   │       │   ├── EmergencyContactEntity.kt
│   │       │   ├── EmergencyLogEntity.kt
│   │       │   └── ...
│   │       ├── mapper/
│   │       │   └── EntityMappers.kt
│   │       └── migrations/
│   │           └── Migrations.kt
│   │
│   ├── network/
│   │   └── src/main/java/com/guidevoice/core/network/
│   │       ├── api/
│   │       │   ├── AiVisionApi.kt
│   │       │   └── GeocodingApi.kt
│   │       ├── firebase/
│   │       │   ├── SharingService.kt
│   │       │   └── AuthService.kt
│   │       └── di/
│   │           └── NetworkModule.kt
│   │
│   ├── ml/
│   │   └── src/main/java/com/guidevoice/core/ml/
│   │       ├── obstacle/
│   │       │   ├── ObstacleDetector.kt
│   │       │   ├── TFLiteObstacleDetector.kt
│   │       │   └── MLKitObstacleDetector.kt
│   │       ├── ocr/
│   │       │   ├── TextRecognizer.kt
│   │       │   └── MLKitTextRecognizer.kt
│   │       ├── labeling/
│   │       │   ├── ImageLabeler.kt
│   │       │   └── MLKitImageLabeler.kt
│   │       └── model/
│   │           ├── DetectedObstacle.kt
│   │           ├── OcrResult.kt
│   │           └── ImageLabel.kt
│   │
│   ├── location/
│   │   └── src/main/java/com/guidevoice/core/location/
│   │       ├── FusedLocationSource.kt
│   │       ├── CompassSource.kt
│   │       ├── GeofenceManager.kt
│   │       └── di/
│   │           └── LocationModule.kt
│   │
│   └── tts/
│       └── src/main/java/com/guidevoice/core/tts/
│           ├── TtsEngine.kt
│           ├── TtsQueueManager.kt
│           ├── Utterance.kt
│           └── di/
│               └── TtsModule.kt
│
├── feature/
│   ├── obstacles/
│   │   └── src/main/java/com/guidevoice/feature/obstacles/
│   │       ├── ObstacleViewModel.kt
│   │       ├── ObstacleScreen.kt
│   │       ├── ObstacleUiState.kt
│   │       └── di/
│   │           └── ObstacleModule.kt
│   │
│   ├── navigation/
│   │   └── src/main/java/com/guidevoice/feature/navigation/
│   │       ├── NavigationViewModel.kt
│   │       ├── NavigationScreen.kt
│   │       ├── NavigationUiState.kt
│   │       ├── voice/
│   │       │   └── NavigationVoiceGuide.kt
│   │       └── di/
│   │           └── NavigationModule.kt
│   │
│   ├── ocr/
│   │   └── src/main/java/com/guidevoice/feature/ocr/
│   │       ├── OcrViewModel.kt
│   │       ├── OcrScreen.kt
│   │       └── OcrUiState.kt
│   │
│   ├── emergency/
│   │   └── src/main/java/com/guidevoice/feature/emergency/
│   │       ├── EmergencyViewModel.kt
│   │       ├── EmergencyOverlay.kt
│   │       ├── EmergencyUiState.kt
│   │       └── di/
│   │           └── EmergencyModule.kt
│   │
│   ├── sharing/
│   │   └── src/main/java/com/guidevoice/feature/sharing/
│   │       ├── SharingViewModel.kt
│   │       ├── SharingScreen.kt
│   │       └── SharingUiState.kt
│   │
│   ├── ai-vision/
│   │   └── src/main/java/com/guidevoice/feature/aivision/
│   │       ├── AiVisionViewModel.kt
│   │       ├── AiVisionScreen.kt
│   │       └── AiVisionUiState.kt
│   │
│   └── settings/
│       └── src/main/java/com/guidevoice/feature/settings/
│           ├── SettingsViewModel.kt
│           ├── SettingsScreen.kt
│           ├── SettingsUiState.kt
│           ├── contacts/
│           │   ├── ContactsViewModel.kt
│           │   └── ContactsScreen.kt
│           └── privacy/
│               ├── PrivacyViewModel.kt
│               └── PrivacyScreen.kt
│
├── domain/
│   └── src/main/java/com/guidevoice/domain/
│       ├── repository/
│       │   ├── TtsRepository.kt
│       │   ├── ObstacleRepository.kt
│       │   ├── LocationRepository.kt
│       │   ├── NavigationRepository.kt
│       │   ├── EmergencyRepository.kt
│       │   ├── LocationSharingRepository.kt
│       │   ├── AiVisionRepository.kt
│       │   ├── ContactsRepository.kt
│       │   └── SettingsRepository.kt
│       ├── usecase/
│       │   ├── obstacle/
│       │   │   ├── DetectObstaclesUseCase.kt
│       │   │   └── SetSensitivityUseCase.kt
│       │   ├── navigation/
│       │   │   ├── PlanRouteUseCase.kt
│       │   │   ├── FollowRouteUseCase.kt
│       │   │   └── RerouteUseCase.kt
│       │   ├── emergency/
│       │   │   ├── TriggerEmergencyUseCase.kt
│       │   │   └── CancelEmergencyUseCase.kt
│       │   ├── ocr/
│       │   │   ├── RecognizeTextUseCase.kt
│       │   │   └── ReadTextAloudUseCase.kt
│       │   ├── ai/
│       │   │   └── DescribeSceneUseCase.kt
│       │   ├── sharing/
│       │   │   ├── StartSharingUseCase.kt
│       │   │   └── StopSharingUseCase.kt
│       │   ├── tts/
│       │   │   └── SpeakUseCase.kt
│       │   └── settings/
│       │       ├── GetSettingsUseCase.kt
│       │       └── UpdateSettingsUseCase.kt
│       └── model/
│           ├── DetectedObstacle.kt
│           ├── EmergencyContact.kt
│           ├── NavigationStep.kt
│           ├── Route.kt
│           ├── SceneDescription.kt
│           ├── SharingSession.kt
│           └── SpeechPriority.kt
│
├── data/
│   └── src/main/java/com/guidevoice/data/
│       ├── repository/
│       │   ├── TtsRepositoryImpl.kt
│       │   ├── ObstacleRepositoryImpl.kt
│       │   ├── LocationRepositoryImpl.kt
│       │   ├── MapboxNavigationRepositoryImpl.kt
│       │   ├── EmergencyRepositoryImpl.kt
│       │   ├── FirebaseSharingRepositoryImpl.kt
│       │   ├── AiVisionRepositoryImpl.kt
│       │   ├── ContactsRepositoryImpl.kt
│       │   └── SettingsRepositoryImpl.kt
│       ├── source/
│       │   ├── local/
│       │   │   ├── LocalTtsDataSource.kt
│       │   │   ├── LocalObstacleDataSource.kt
│       │   │   └── LocalOcrDataSource.kt
│       │   └── remote/
│       │       ├── RemoteAiVisionDataSource.kt
│       │       └── RemoteSharingDataSource.kt
│       └── mapper/
│           ├── ObstacleMapper.kt
│           ├── NavigationMapper.kt
│           └── ContactMapper.kt
│
├── buildSrc/
│   ├── Dependencies.kt
│   └── Versions.kt
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```
