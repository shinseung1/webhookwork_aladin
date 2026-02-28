# Webhook Account Changes 처리 서버

외부 시스템(Apple/파트너/내부)에서 전달되는 계정 변경 Webhook 이벤트를 수신하여
안전하게 저장하고, 중복/재전송에 동일하게 처리(Idempotent)하며, 계정 상태를 갱신하는 서버입니다.

---

## 기술 스택

| 항목 | 사용 기술 |
|---|---|
| 언어 | Kotlin 2.2.0 |
| 웹 프레임워크 | Ktor 2.3.12 (Netty) |
| DB | SQLite 3 (sqlite-jdbc 3.46.0.0) |
| 직렬화 | kotlinx-serialization-json 1.7.3 |
| 테스트 | kotlin.test + JUnit5 + MockK 1.13.12 |
| 빌드 | Gradle (Kotlin DSL) |

---

## 프로젝트 구조

```
src/
├── main/kotlin/com/webhook/
│   ├── Application.kt                  # 서버 진입점 (main)
│   ├── domain/Models.kt                # 도메인 모델 (Account, WebhookEvent, 열거형)
│   ├── database/DatabaseConfig.kt      # SQLite 연결 & 스키마 초기화
│   ├── repository/
│   │   ├── AccountRepository.kt        # 계정 CRUD + upsert
│   │   └── EventRepository.kt          # 이벤트 저장 & 상태 갱신
│   ├── service/
│   │   ├── SignatureService.kt         # HMAC-SHA256 서명 생성/검증
│   │   ├── EventProcessorService.kt    # 이벤트 타입별 비즈니스 로직
│   │   └── WebhookService.kt           # 수신 흐름 조율 (검증→저장→처리)
│   └── routing/Routes.kt               # API 라우트 핸들러
└── test/kotlin/com/webhook/
    ├── service/
    │   ├── SignatureServiceTest.kt      # HMAC 서명 단위 테스트
    │   ├── WebhookServiceTest.kt        # 수신 흐름 단위 테스트 (Mock)
    │   └── EventProcessorServiceTest.kt # 이벤트 처리 단위 테스트 (Mock)
    ├── repository/
    │   ├── AccountRepositoryTest.kt     # 계정 저장소 통합 테스트 (SQLite)
    │   └── EventRepositoryTest.kt       # 이벤트 저장소 통합 테스트 (SQLite)
    └── integration/
        └── WebhookIntegrationTest.kt    # 전체 API E2E 통합 테스트
```

---

## DB 스키마

```sql
-- 계정 테이블
CREATE TABLE IF NOT EXISTS accounts (
    account_key TEXT PRIMARY KEY,
    email       TEXT,
    status      TEXT NOT NULL DEFAULT 'ACTIVE',  -- ACTIVE | DELETED | APPLE_DELETED
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);

-- 이벤트 테이블 (event_id PRIMARY KEY → DB 레벨 Idempotency 보장)
CREATE TABLE IF NOT EXISTS webhook_events (
    event_id      TEXT PRIMARY KEY,
    event_type    TEXT NOT NULL,
    account_key   TEXT NOT NULL,
    payload       TEXT NOT NULL,
    status        TEXT NOT NULL DEFAULT 'RECEIVED',  -- RECEIVED | PROCESSING | DONE | FAILED
    error_message TEXT,
    created_at    INTEGER NOT NULL,
    processed_at  INTEGER
);
```

---

## 실행 방법

### 사전 요구 사항

- JDK 17 이상
- Gradle (또는 프로젝트 내 `./gradlew` 사용)

### 1. 빌드

```bash
./gradlew build
```

### 2. 환경변수 설정

| 환경변수 | 기본값 | 설명 |
|---|---|---|
| `WEBHOOK_SECRET` | `default_secret` | HMAC-SHA256 서명 검증용 시크릿 |
| `DB_URL` | `jdbc:sqlite:webhook.db` | SQLite DB 경로 |
| `PORT` | `8080` | 서버 포트 |

### 3. 서버 실행

```bash
# 환경변수와 함께 실행
WEBHOOK_SECRET=my_secret PORT=8080 ./gradlew run

# 또는 jar 빌드 후 실행
./gradlew jar
WEBHOOK_SECRET=my_secret java -jar build/libs/webhookwork_aladin-1.0-SNAPSHOT.jar
```

### 4. 동작 확인 (curl 예시)

```bash
# 서명 생성 (Python)
SECRET="my_secret"
PAYLOAD='{"eventType":"EMAIL_FORWARDING_CHANGED","accountKey":"user1","data":{"newEmail":"new@example.com"}}'
SIG=$(echo -n "$PAYLOAD" | openssl dgst -sha256 -hmac "$SECRET" | awk '{print "sha256="$2}')

# Webhook 전송
curl -X POST http://localhost:8080/webhooks/account-changes \
  -H "Content-Type: application/json" \
  -H "X-Event-Id: evt-001" \
  -H "X-Signature: $SIG" \
  -d "$PAYLOAD"

# 계정 상태 조회
curl http://localhost:8080/accounts/user1

# 이벤트 결과 조회
curl http://localhost:8080/inbox/events/evt-001
```

---

## API 명세

### POST /webhooks/account-changes

계정 변경 Webhook 이벤트를 수신합니다.

**요청 헤더**

| 헤더 | 필수 | 설명 |
|---|---|---|
| `X-Event-Id` | 필수 | 이벤트 고유 ID (Idempotency 키) |
| `X-Signature` | 필수 | `sha256=<HMAC-SHA256-hex>` 형식의 서명 |
| `Content-Type` | 필수 | `application/json` |

**요청 바디**

```json
{
  "eventType": "EMAIL_FORWARDING_CHANGED",
  "accountKey": "user123",
  "data": {
    "newEmail": "new@example.com"
  }
}
```

**지원 eventType**

| eventType | 설명 | data 필드 |
|---|---|---|
| `EMAIL_FORWARDING_CHANGED` | 이메일 변경 | `newEmail` (필수) |
| `ACCOUNT_DELETED` | 서비스 내 계정 삭제 | 없음 |
| `APPLE_ACCOUNT_DELETED` | Apple 계정 영구 삭제 | 없음 |

**응답**

| 상태 | 응답 코드 | status 값 | 설명 |
|---|---|---|---|
| 정상 수신 | 200 | `ok` | 이벤트 수신 및 처리 완료 |
| 이미 처리됨 | 200 | `already_processed` | 동일 eventId, DONE 상태 |
| 처리 중 | 200 | `processing` | 동일 eventId, PROCESSING 상태 |
| 처리 실패 | 200 | `failed` | 동일 eventId, FAILED 상태 |
| 잘못된 서명 | 401 | `unauthorized` | HMAC 서명 불일치 |
| 헤더 누락 | 400 | - | 필수 헤더 없음 |
| 잘못된 JSON | 400 | `bad_request` | 페이로드 파싱 실패 |

```json
// 성공 응답 예시
{
  "status": "ok",
  "message": "수신 완료",
  "eventId": "evt-001"
}

// 중복 응답 예시
{
  "status": "already_processed",
  "message": "이미 처리됨",
  "eventId": "evt-001"
}
```

---

### GET /accounts/{accountKey}

계정의 현재 상태를 조회합니다.

**응답 (200 OK)**

```json
{
  "accountKey": "user123",
  "email": "new@example.com",
  "status": "ACTIVE",
  "createdAt": 1700000000000,
  "updatedAt": 1700000001000
}
```

| status 값 | 의미 |
|---|---|
| `ACTIVE` | 정상 계정 |
| `DELETED` | 서비스 내 탈퇴 |
| `APPLE_DELETED` | Apple 계정 영구 삭제 |

**오류 응답**

- `404 Not Found` — 계정이 존재하지 않을 때

---

### GET /inbox/events/{eventId}

이벤트 처리 결과를 조회합니다.

**응답 (200 OK)**

```json
{
  "eventId": "evt-001",
  "eventType": "EMAIL_FORWARDING_CHANGED",
  "accountKey": "user123",
  "payload": "{...원본 페이로드...}",
  "status": "DONE",
  "errorMessage": null,
  "createdAt": 1700000000000,
  "processedAt": 1700000001000
}
```

| status 값 | 의미 |
|---|---|
| `RECEIVED` | 수신 완료, 처리 대기 |
| `PROCESSING` | 처리 중 |
| `DONE` | 처리 완료 |
| `FAILED` | 처리 실패 (`errorMessage` 포함) |

**오류 응답**

- `404 Not Found` — 이벤트가 존재하지 않을 때

---

### POST /inbox/process

수동 처리 트리거 (선택적 엔드포인트). 비동기 방식 전환 시 활용합니다.

**응답 (200 OK)**
```json
{ "message": "Processing trigger received" }
```

---

## 이벤트 처리 흐름

```
[외부 시스템]
    │
    │ POST /webhooks/account-changes
    │ Headers: X-Event-Id, X-Signature
    ▼
[WebhookService]
    │
    ├─ 1. HMAC-SHA256 서명 검증
    │       실패 → 401 Unauthorized
    │
    ├─ 2. Idempotency 체크 (eventId 조회)
    │       존재 시 → 200 + 현재 상태 반환 (저장/처리 Skip)
    │
    ├─ 3. 이벤트 저장 (status: RECEIVED)
    │
    └─ 4. 동기 처리 (EventProcessorService)
            │
            ├─ status: PROCESSING
            │
            ├─ EMAIL_FORWARDING_CHANGED  → accounts.email 갱신
            ├─ ACCOUNT_DELETED           → accounts.status = DELETED
            ├─ {X}_ACCOUNT_DELETED       → accounts.status = {X}_DELETED
            │
            ├─ 성공 → status: DONE
            └─ 실패 → status: FAILED + error_message 저장
```

---

## 테스트 실행

```bash
# 전체 테스트 실행
./gradlew test

# 테스트 결과 보고서 확인
open build/reports/tests/test/index.html
```

---

## 테스트 케이스 목록

### SignatureServiceTest (9개) — HMAC 서명 단위 테스트

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | sign - sha256 접두어를 포함한 서명을 반환해야 한다 | `sha256=` 접두어 포함 여부 |
| 2 | sign - 동일 입력에 대해 항상 같은 서명을 반환해야 한다 | 결정론적 서명 |
| 3 | sign - secret이 다르면 다른 서명을 반환해야 한다 | secret 민감도 |
| 4 | sign - 서명 길이는 정확히 71자여야 한다 | 포맷 무결성 |
| 5 | verify - 유효한 서명 검증 성공 | 정상 검증 |
| 6 | verify - 잘못된 secret으로 서명하면 검증 실패 | 잘못된 시크릿 |
| 7 | verify - 페이로드가 변조되면 검증 실패 | 변조 감지 |
| 8 | verify - 빈/공백 서명이면 검증 실패 | 빈 서명 처리 |
| 9 | verify - sha256 접두어 없는 서명이면 검증 실패 | 포맷 검증 |

### WebhookServiceTest (11개) — 수신 흐름 단위 테스트 (Mock)

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | 유효한 서명이면 200 OK를 반환하고 이벤트를 저장해야 한다 | 정상 수신 |
| 2 | 서명 검증 실패 시 401 Unauthorized를 반환해야 한다 | **필수: 서명 실패** |
| 3 | 서명 헤더가 빈 문자열이면 401을 반환해야 한다 | 빈 서명 |
| 4 | 다른 secret으로 서명하면 401을 반환해야 한다 | 잘못된 시크릿 |
| 5 | 동일 eventId - DONE 상태이면 already_processed를 반환해야 한다 | **필수: 중복 처리 방지** |
| 6 | 동일 eventId - PROCESSING 상태이면 processing을 반환해야 한다 | 처리 중 응답 |
| 7 | 동일 eventId - FAILED 상태이면 failed를 반환해야 한다 | 실패 상태 응답 |
| 8 | 동일 eventId - RECEIVED 상태이면 received를 반환해야 한다 | 수신 상태 응답 |
| 9 | 처리가 실패해도 이벤트는 저장되고 200을 반환해야 한다 | 저장 보장 |
| 10 | JSON 형식이 아닌 payload는 400 Bad Request를 반환해야 한다 | 잘못된 페이로드 |
| 11 | 중복 전송 시 processorService를 호출하지 않아야 한다 | 중복 처리 Skip |

### EventProcessorServiceTest (9개) — 이벤트 처리 단위 테스트 (Mock)

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | EMAIL_FORWARDING_CHANGED - 이메일이 갱신되고 DONE 상태가 되어야 한다 | **필수: 이메일 갱신** |
| 2 | EMAIL_FORWARDING_CHANGED - newEmail 없으면 FAILED 처리 | **필수: 실패 기록** |
| 3 | ACCOUNT_DELETED - 계정 상태가 DELETED로 변경되어야 한다 | **필수: 계정 삭제** |
| 4 | APPLE_ACCOUNT_DELETED - 계정 상태가 APPLE_DELETED로 변경되어야 한다 | **필수: Apple 삭제** |
| 5 | 처리 중에는 PROCESSING을 먼저 설정 후 DONE으로 전환해야 한다 | 상태 전환 순서 |
| 6 | 실패 시에도 PROCESSING → FAILED 순서여야 한다 | 실패 상태 순서 |
| 7 | 알 수 없는 이벤트 타입은 FAILED + error_message를 저장해야 한다 | 미지원 타입 처리 |
| 8 | GOOGLE_ACCOUNT_DELETED - APPLE_DELETED(폴백) 상태로 변경 | 미등록 PREFIX 폴백 |
| 9 | 잘못된 JSON payload는 FAILED 처리 | JSON 파싱 실패 |

### AccountRepositoryTest (11개) — SQLite 통합 테스트

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | 존재하지 않는 accountKey는 null을 반환해야 한다 | 미존재 조회 |
| 2 | upsert 후 findByKey로 조회할 수 있어야 한다 | 저장 및 조회 |
| 3 | upsert은 기존 계정을 덮어써야 한다 | Upsert 동작 |
| 4 | email이 null인 계정을 저장하고 조회할 수 있어야 한다 | Null 이메일 처리 |
| 5 | updateEmail - 기존 계정의 이메일을 갱신해야 한다 | 이메일 갱신 |
| 6 | updateEmail - 계정이 없으면 자동 생성해야 한다 | 계정 자동 생성 |
| 7 | updateEmail - updated_at이 갱신되어야 한다 | 타임스탬프 갱신 |
| 8 | updateStatus - 계정 상태를 DELETED로 변경해야 한다 | DELETED 전환 |
| 9 | updateStatus - 계정 상태를 APPLE_DELETED로 변경해야 한다 | APPLE_DELETED 전환 |
| 10 | updateStatus - 계정이 없으면 자동 생성해야 한다 | 계정 자동 생성 |
| 11 | 서로 다른 계정은 독립적으로 관리되어야 한다 | 격리 보장 |

### EventRepositoryTest (10개) — SQLite 통합 테스트

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | 존재하지 않는 eventId는 null을 반환해야 한다 | 미존재 조회 |
| 2 | 저장된 이벤트를 eventId로 조회할 수 있어야 한다 | 저장 및 조회 |
| 3 | 동일한 eventId로 두 번 저장하면 예외가 발생해야 한다 | **DB Idempotency (UNIQUE 제약)** |
| 4 | errorMessage 없이 저장하면 null로 조회되어야 한다 | Null 처리 |
| 5 | processedAt 없이 저장하면 null로 조회되어야 한다 | Null 처리 |
| 6 | PROCESSING으로 상태를 갱신할 수 있어야 한다 | 상태 갱신 |
| 7 | DONE 상태로 갱신하면 processedAt이 설정되어야 한다 | 완료 타임스탬프 |
| 8 | FAILED 상태와 error_message가 함께 저장되어야 한다 | **필수: 실패 기록** |
| 9 | PROCESSING 상태에서는 processedAt이 null이어야 한다 | 처리 중 Null 유지 |
| 10 | RECEIVED → PROCESSING → DONE/FAILED 전환 순서 | 상태 머신 검증 |

### WebhookIntegrationTest (18개) — 전체 API E2E 통합 테스트

| # | 테스트명 | 검증 내용 |
|---|---|---|
| 1 | 유효한 서명으로 webhook 전송 시 200을 반환해야 한다 | **필수: 서명 검증 성공** |
| 2 | 잘못된 서명으로 전송 시 401을 반환해야 한다 | **필수: 서명 검증 실패** |
| 3 | X-Event-Id 헤더 누락 시 400을 반환해야 한다 | 헤더 누락 |
| 4 | X-Signature 헤더 누락 시 400을 반환해야 한다 | 헤더 누락 |
| 5 | 동일 eventId 재전송 시 already_processed를 반환해야 한다 | **필수: 중복 처리 방지** |
| 6 | 동일 eventId 재전송 시 계정 처리는 한 번만 일어나야 한다 | 멱등성 보장 |
| 7 | EMAIL_FORWARDING_CHANGED 처리 후 계정 이메일이 갱신되어야 한다 | **필수: 이메일 갱신 확인** |
| 8 | EMAIL_FORWARDING_CHANGED 이후 이벤트 상태가 DONE이어야 한다 | DONE 상태 확인 |
| 9 | ACCOUNT_DELETED 처리 후 계정 상태가 DELETED가 되어야 한다 | **필수: DELETED 확인** |
| 10 | ACCOUNT_DELETED 이후 이벤트 상태가 DONE이어야 한다 | DONE 상태 확인 |
| 11 | APPLE_ACCOUNT_DELETED 처리 후 계정 상태가 APPLE_DELETED가 되어야 한다 | APPLE_DELETED 확인 |
| 12 | EMAIL_FORWARDING_CHANGED에 newEmail 없으면 이벤트가 FAILED로 기록되어야 한다 | **필수: FAILED + error_message** |
| 13 | 알 수 없는 이벤트 타입이면 FAILED로 기록되어야 한다 | 미지원 타입 FAILED |
| 14 | 존재하지 않는 계정 조회 시 404를 반환해야 한다 | 계정 미존재 |
| 15 | 존재하지 않는 eventId 조회 시 404를 반환해야 한다 | 이벤트 미존재 |
| 16 | 이벤트 조회 시 eventId, eventType, accountKey 필드를 포함해야 한다 | 응답 구조 검증 |
| 17 | 이메일 변경 후 계정 삭제 시 최종 상태가 DELETED여야 한다 | 연속 이벤트 처리 |
| 18 | POST inbox/process 엔드포인트는 200을 반환해야 한다 | 선택 엔드포인트 |

> **총 테스트: 68개** | 필수 시나리오 전체 커버
