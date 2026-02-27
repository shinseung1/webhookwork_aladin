아래 요구사항을 만족하는 account management Webhook 처리 서버(Kotlin + SQLite3) 를 설계하려고 해
(요구사항: HMAC 서명검증 X-Signature + WEBHOOK_SECRET, X-Event-Id 기반 멱등, 이벤트 상태(RECEIVED→PROCESSING→DONE/FAILED), 이벤트 저장 필수, 3개 이벤트 타입 처리, 조회 API 2개 + webhook 수신 1개, 테스트 시나리오 5개, 커버리지 80% 이상, HTTP/DB/비즈니스 로직 분리)

요청:

요구사항을 기능 요구사항 / 비기능 요구사항(보안, 안정성, 성능, 관측 가능성)으로 재정리해줘.
설계에서 반드시 “결정해야 하는 항목들”을 리스트업하고, 각 항목에 대해 추천 선택지와 이유(트레이드오프 포함)를 제시해줘.
예: 처리 방식(수신 후 즉시 처리 vs 비동기), 멱등 처리 방식(DB 유니크/상태 머신), 트랜잭션 경계, 실패 재시도 정책, 응답 정책(DONE/PROCESSING/FAILED 시 200 응답 형태)
권장 아키텍처를 DDD-lite 형태로 제안해줘:
패키지 구조(Controller/UseCase/Domain/Repository/Infrastructure 등)
각 레이어의 책임/금지사항(HTTP에서 DB 직접 접근 금지 등)
SQLite 스키마 초안을 제안해줘:
events(inbox) 테이블 컬럼, accounts 테이블 컬럼
status 값과 제약조건(CHECK), 인덱스 권장
X-Event-Id를 PK/UNIQUE로 쓰는 방식
상태 머신을 명확히 정의해줘:
상태 전이 규칙
동일 eventId 재전송 시 상태별 반환 정책(“이미 처리됨/처리 중/실패”)
동시성 상황에서 안전하게 만들기 위한 DB 업데이트 패턴(조건부 UPDATE 등)
테스트 전략을 “요구사항 테스트 케이스”로 매핑해서 제안해줘:
필수 5개 시나리오를 통합/단위 테스트로 어떻게 구성할지
커버리지 80%를 의미 있게 달성하는 방법
주의:

코드는 우선 최소화하고, 설계와 근거 중심으로 답변해줘.
내가 README에 작성할수 있도록 구조적으로 정리해줘.



# Webhook 처리 서버 설계 문서

---

## 1. 요구사항 재정리

### 기능 요구사항 (Functional Requirements)

| # | 요구사항 | 상세 |
|---|---------|------|
| F-1 | Webhook 수신 | `POST /webhook` — X-Signature, X-Event-Id 헤더 포함 요청 수신 |
| F-2 | 이벤트 저장 | 수신 즉시 events(inbox) 테이블에 영속화 |
| F-3 | 이벤트 타입 처리 | `account.created`, `account.updated`, `account.deleted` 3종 |
| F-4 | 상태 전이 | `RECEIVED → PROCESSING → DONE \| FAILED` |
| F-5 | 멱등 처리 | X-Event-Id로 중복 요청 식별 및 동일 응답 반환 |
| F-6 | 조회 API #1 | `GET /events/{eventId}` — 단건 이벤트 조회 |
| F-7 | 조회 API #2 | `GET /accounts/{accountId}` — 계정 최신 상태 조회 |

### 비기능 요구사항 (Non-Functional Requirements)

#### 보안 (Security)
- HMAC-SHA256 서명 검증: `X-Signature: sha256=<hex>` vs `HMAC(WEBHOOK_SECRET, body)`
- 서명 불일치 시 즉시 `401` 반환, 본문 처리 금지
- WEBHOOK_SECRET 환경변수로만 주입, 코드/DB 저장 금지

#### 안정성 (Reliability)
- DB 쓰기 실패 시 `500` 반환 (재전송 유도)
- 동일 eventId 동시 요청 시 하나만 처리 (DB UNIQUE 제약으로 보장)
- 비즈니스 처리 실패는 `FAILED` 상태 기록 후 `200` 반환 (at-least-once 수신 보장)

#### 성능 (Performance)
- SQLite WAL 모드 활성화 (읽기/쓰기 동시성)
- 이벤트 처리는 수신 즉시 동기 처리 (단일 인스턴스 전제, 큐 불필요)

#### 관측 가능성 (Observability)
- 모든 이벤트 수신/상태 변경 로그 기록 (eventId, type, status, timestamp)
- 실패 시 error_message 컬럼 기록
- `GET /events/{eventId}` 로 현재 상태 추적 가능

---

## 2. 설계 결정 항목

### D-1. 처리 방식: 동기 즉시 처리 vs 비동기 큐

| | 동기 즉시 처리 ✅ | 비동기 큐 |
|--|----------------|---------|
| 구현 복잡도 | 낮음 | 높음 (Worker, Queue 필요) |
| 응답 시간 | 처리 완료 후 응답 | 즉시 202 반환 |
| 재시도 주체 | 발신자 | 내부 Worker |
| 트랜잭션 보장 | 쉬움 | 어려움 (분산 트랜잭션) |
| 적합 규모 | 단일 인스턴스 ✅ | 고가용성 클러스터 |

**권장: 동기 즉시 처리**
- SQLite 단일 파일 DB 특성과 부합
- 요구사항이 복잡한 큐잉 인프라를 명시하지 않음
- 트레이드오프: 처리가 느린 이벤트는 타임아웃 위험 → 처리 로직을 빠르게 유지

---

### D-2. 멱등 처리 방식: DB UNIQUE vs 상태 머신 조건부 UPDATE

```
방식 A: INSERT OR IGNORE (UNIQUE 제약)
  → 삽입 성공 여부로 중복 판단. 단순하지만 "이미 있음"만 알 수 있음.

방식 B: 상태 머신 기반 조건부 UPDATE ✅
  → SELECT-then-conditionalUPDATE. 현재 상태에 따라 다른 응답 가능.
```

**권장: 방식 B (상태 머신 조건부 UPDATE)**
- RECEIVED/PROCESSING/DONE/FAILED 상태별로 다른 HTTP 응답 가능
- `UPDATE events SET status='PROCESSING' WHERE event_id=? AND status='RECEIVED'` 패턴으로 동시성 안전
- SQLite의 직렬화 트랜잭션과 결합 시 race condition 방지

---

### D-3. 트랜잭션 경계

```
[단일 트랜잭션 범위]
  1. events INSERT (status=RECEIVED)
  2. 비즈니스 로직 실행 (accounts 테이블 변경)
  3. events UPDATE (status=DONE or FAILED)

→ 셋이 하나의 트랜잭션. 어느 단계든 실패 시 전체 롤백 후 500 반환.
```

**주의**: 외부 I/O(HTTP 콜백 등)는 트랜잭션 내부에 포함 금지

---

### D-4. 실패 재시도 정책

| 실패 유형 | 처리 | HTTP 응답 |
|---------|------|---------|
| 서명 검증 실패 | 즉시 거절 | 401 |
| 이미 처리 완료 | 캐시된 결과 반환 | 200 |
| 처리 중 (중복) | 현재 상태 반환 | 200 |
| DB 저장 실패 | 재시도 유도 | 500 |
| 비즈니스 로직 실패 | FAILED 기록 | 200 |

**재시도는 발신자 책임**: 500 응답 시 발신자가 재전송 → X-Event-Id 멱등으로 안전

---

### D-5. 응답 정책

```json
// DONE 상태 (정상 처리 완료)
HTTP 200
{ "eventId": "...", "status": "DONE" }

// PROCESSING 상태 (중복 수신, 처리 중)
HTTP 200
{ "eventId": "...", "status": "PROCESSING", "message": "already processing" }

// FAILED 상태 (중복 수신, 이전에 실패)
HTTP 200
{ "eventId": "...", "status": "FAILED", "message": "previously failed" }

// 서명 검증 실패
HTTP 401
{ "error": "invalid signature" }
```

**왜 FAILED도 200?**: Webhook 발신자는 5xx 시만 재전송하므로, 영구 실패는 200으로 응답해야 무한 재전송 루프 방지

---

## 3. 권장 아키텍처 (DDD-lite)

### 패키지 구조

```
src/main/kotlin/com/example/webhook/
├── WebhookApplication.kt
│
├── presentation/                    # HTTP 레이어
│   ├── WebhookController.kt         # POST /webhook
│   ├── EventQueryController.kt      # GET /events/{eventId}
│   ├── AccountQueryController.kt    # GET /accounts/{accountId}
│   └── dto/
│       ├── WebhookRequest.kt
│       └── WebhookResponse.kt
│
├── application/                     # UseCase 레이어
│   ├── ProcessWebhookUseCase.kt     # 핵심 처리 흐름 조율
│   ├── GetEventUseCase.kt
│   └── GetAccountUseCase.kt
│
├── domain/                          # 비즈니스 규칙
│   ├── model/
│   │   ├── Event.kt                 # eventId, type, status, payload
│   │   ├── EventStatus.kt           # enum: RECEIVED, PROCESSING, DONE, FAILED
│   │   ├── EventType.kt             # enum: ACCOUNT_CREATED, UPDATED, DELETED
│   │   └── Account.kt
│   ├── service/
│   │   ├── SignatureVerifier.kt     # HMAC 검증 순수 함수
│   │   └── AccountEventHandler.kt  # 이벤트 타입별 비즈니스 로직
│   └── repository/
│       ├── EventRepository.kt       # interface
│       └── AccountRepository.kt    # interface
│
└── infrastructure/                  # 외부 의존성
    ├── db/
    │   ├── DatabaseConfig.kt        # SQLite 연결, WAL 설정
    │   ├── SqliteEventRepository.kt
    │   └── SqliteAccountRepository.kt
    └── config/
        └── AppConfig.kt             # 환경변수 로딩
```

### 레이어별 책임 / 금지사항

```
┌─────────────────────────────────────────────────────────┐
│ presentation (Controller)                               │
│  ✅ HTTP 파싱, 헤더 추출, DTO 변환, 상태코드 결정          │
│  ❌ DB 직접 접근 금지 / 비즈니스 규칙 금지                 │
├─────────────────────────────────────────────────────────┤
│ application (UseCase)                                   │
│  ✅ 처리 흐름 조율, 트랜잭션 경계 정의, 도메인 서비스 호출  │
│  ❌ HTTP 객체 참조 금지 / SQL 직접 작성 금지               │
├─────────────────────────────────────────────────────────┤
│ domain (Model + Service)                                │
│  ✅ 상태 전이 규칙, HMAC 검증, 비즈니스 규칙               │
│  ❌ 프레임워크 의존 금지 / 외부 I/O 금지                   │
├─────────────────────────────────────────────────────────┤
│ infrastructure (Repository impl)                        │
│  ✅ SQL 실행, DB 연결 관리                                │
│  ❌ 비즈니스 로직 포함 금지                                │
└─────────────────────────────────────────────────────────┘
```

---

## 4. SQLite 스키마 초안

### events 테이블 (Inbox Pattern)

```sql
CREATE TABLE IF NOT EXISTS events (
    event_id        TEXT        NOT NULL,   -- X-Event-Id (UNIQUE, 멱등 키)
    event_type      TEXT        NOT NULL,   -- account.created | account.updated | account.deleted
    status          TEXT        NOT NULL DEFAULT 'RECEIVED',
    payload         TEXT        NOT NULL,   -- raw JSON body
    account_id      TEXT,                   -- payload에서 파싱, 조회 최적화용
    error_message   TEXT,                   -- FAILED 시 원인
    received_at     TEXT        NOT NULL DEFAULT (datetime('now')),
    processed_at    TEXT,                   -- DONE/FAILED 전이 시점

    PRIMARY KEY (event_id),

    CHECK (status IN ('RECEIVED', 'PROCESSING', 'DONE', 'FAILED')),
    CHECK (event_type IN ('account.created', 'account.updated', 'account.deleted'))
);

-- 계정별 이벤트 이력 조회
CREATE INDEX IF NOT EXISTS idx_events_account_id ON events(account_id);
-- 상태별 모니터링
CREATE INDEX IF NOT EXISTS idx_events_status ON events(status);
```

### accounts 테이블

```sql
CREATE TABLE IF NOT EXISTS accounts (
    account_id      TEXT        NOT NULL,
    name            TEXT        NOT NULL,
    email           TEXT,
    status          TEXT        NOT NULL DEFAULT 'ACTIVE',
    created_at      TEXT        NOT NULL DEFAULT (datetime('now')),
    updated_at      TEXT        NOT NULL DEFAULT (datetime('now')),
    deleted_at      TEXT,                   -- soft delete

    PRIMARY KEY (account_id),

    CHECK (status IN ('ACTIVE', 'DELETED'))
);
```

### 설계 포인트

```
event_id → PRIMARY KEY (=UNIQUE): INSERT 충돌로 중복 감지
payload  → TEXT(JSON): 원본 보존, 재처리 가능
account_id → events에 비정규화: accounts JOIN 없이 이력 조회 가능
soft delete → deleted_at NULL 체크로 논리 삭제 (이력 보존)
```

---

## 5. 상태 머신 정의

### 상태 전이 규칙

```
                  ┌──────────────────────────────────────────┐
                  │          Webhook 수신 (X-Event-Id)        │
                  └──────────────┬───────────────────────────┘
                                 │
                    ┌────────────▼────────────┐
                    │        RECEIVED          │  ← INSERT INTO events
                    └────────────┬────────────┘
                                 │
              UPDATE status='PROCESSING' WHERE status='RECEIVED'
                                 │ (조건부 UPDATE, 0 rows → 중복 감지)
                    ┌────────────▼────────────┐
                    │       PROCESSING         │
                    └──────┬──────────┬───────┘
                           │          │
              [성공]        │          │   [비즈니스 오류]
                    ┌──────▼──┐  ┌────▼──────┐
                    │  DONE   │  │  FAILED   │
                    └─────────┘  └───────────┘
```

### 동일 eventId 재전송 시 상태별 반환 정책

```
현재 상태      │ 처리 행동                          │ HTTP 응답
──────────────┼───────────────────────────────────┼──────────────────────────
RECEIVED      │ PROCESSING으로 전이 후 처리 진행    │ 200 { status: "DONE" }
PROCESSING    │ 처리 중으로 판단, 즉시 반환          │ 200 { status: "PROCESSING" }
DONE          │ 멱등 응답 (캐시된 결과)              │ 200 { status: "DONE" }
FAILED        │ 이전 실패 응답 반환                  │ 200 { status: "FAILED", message }
미존재         │ 신규 처리 시작                      │ 200 { status: "DONE" }
```

### 동시성 안전 패턴

```sql
-- Step 1: 원자적 상태 선점 (RECEIVED → PROCESSING)
UPDATE events
SET status = 'PROCESSING'
WHERE event_id = :eventId
  AND status   = 'RECEIVED';

-- affectedRows == 0 이면 이미 처리 중 또는 완료 → 현재 상태 조회 후 응답

-- Step 2: 비즈니스 로직 실행 (accounts 테이블 변경)

-- Step 3: 최종 상태 기록
UPDATE events
SET status       = 'DONE',         -- 또는 'FAILED'
    processed_at = datetime('now'),
    error_message = :errorMsg       -- FAILED 시만
WHERE event_id = :eventId
  AND status   = 'PROCESSING';
```

**SQLite 직렬화 보장**: WAL 모드에서도 쓰기는 직렬화. `BEGIN IMMEDIATE` 트랜잭션으로 동시 쓰기 충돌 방지

---

## 6. 테스트 전략

### 필수 5개 시나리오 → 테스트 매핑

| # | 시나리오 | 테스트 종류 | 검증 포인트 |
|---|---------|-----------|-----------|
| T-1 | 정상 Webhook 처리 | 통합 | 올바른 서명 → 200, DB status=DONE, accounts 반영 |
| T-2 | 서명 검증 실패 | 단위+통합 | 잘못된 서명 → 401, events INSERT 없음 |
| T-3 | 멱등성 (중복 전송) | 통합 | 동일 eventId 2회 → 모두 200, DB 1건만 존재 |
| T-4 | 동시 중복 요청 | 통합 | 동시 2요청 → 1개만 PROCESSING 선점, 1개는 200 즉시 반환 |
| T-5 | 비즈니스 실패 처리 | 단위+통합 | 잘못된 payload → 200, status=FAILED, error_message 기록 |

### 계층별 테스트 구성

```
test/
├── unit/
│   ├── domain/
│   │   ├── SignatureVerifierTest.kt       # T-2: HMAC 검증 로직 단독
│   │   ├── AccountEventHandlerTest.kt    # T-5: 각 이벤트 타입 처리 로직
│   │   └── EventStatusMachineTest.kt     # 상태 전이 규칙 검증
│   └── application/
│       └── ProcessWebhookUseCaseTest.kt  # Mock Repository로 흐름 검증
│
└── integration/
    ├── WebhookControllerTest.kt           # T-1,T-2,T-3: HTTP 엔드투엔드
    ├── IdempotencyTest.kt                 # T-3,T-4: 멱등/동시성
    └── QueryApiTest.kt                    # GET /events, GET /accounts
```

### 커버리지 80% 달성 전략

```
[높은 커버리지 레이어]
  domain/service/*      → 외부 의존성 없음, 단위 테스트 용이 → 목표 95%+
  application/usecase/* → Mock 주입으로 전 분기 커버         → 목표 90%+
  infrastructure/db/*   → 인메모리 SQLite(:memory:)로 통합 테스트 → 목표 80%+

[커버리지 제외 대상]
  WebhookApplication.kt (main 진입점)
  DatabaseConfig.kt (환경설정, 단순 초기화)

[분기 커버리지 핵심]
  ProcessWebhookUseCase: RECEIVED/PROCESSING/DONE/FAILED 4개 분기
  SignatureVerifier: 일치/불일치 2개 분기
  AccountEventHandler: created/updated/deleted 3개 이벤트 타입
```

### 인메모리 DB 테스트 설정

```kotlin
// 통합 테스트용 - 실제 SQL 실행, 빠른 속도
val testDb = DriverManager.getConnection("jdbc:sqlite::memory:")
// 각 테스트 전 스키마 재생성으로 격리
```

---

## 요약: 핵심 설계 결정

```
결정 사항              선택               이유
─────────────────────────────────────────────────────────
처리 방식             동기 즉시           SQLite 단일 인스턴스, 구현 단순성
멱등 처리             상태 머신 조건부 UPDATE  상태별 응답 분기 필요
트랜잭션 경계         이벤트+계정 단일 TX    원자성 보장
실패 응답             200 (FAILED 기록)   발신자 무한 재전송 루프 방지
UNIQUE 키             event_id PK        INSERT 충돌로 중복 1차 방어
동시성 보호           UPDATE WHERE status='RECEIVED'  선점 패턴
```