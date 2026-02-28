package com.webhook.routing

import com.webhook.domain.ErrorResponse
import com.webhook.repository.AccountRepository
import com.webhook.repository.EventRepository
import com.webhook.service.WebhookService
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

// ─── POST /webhooks/account-changes ─────────────────────────────────────────

fun Route.webhookRoutes(webhookService: WebhookService) {
    post("/webhooks/account-changes") {
        val eventId = call.request.header("X-Event-Id")
            ?: return@post call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("Missing X-Event-Id header")
            )

        val signature = call.request.header("X-Signature")
            ?: return@post call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("Missing X-Signature header")
            )

        val rawBody = call.receiveText()
        val (statusCode, response) = webhookService.receive(eventId, signature, rawBody)
        call.respond(statusCode, response)
    }
}

// ─── GET /accounts/{accountKey} ─────────────────────────────────────────────

fun Route.accountRoutes(accountRepository: AccountRepository) {
    get("/accounts/{accountKey}") {
        val accountKey = call.parameters["accountKey"]
            ?: return@get call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("Missing accountKey")
            )

        val account = accountRepository.findByKey(accountKey)
            ?: return@get call.respond(
                HttpStatusCode.NotFound,
                ErrorResponse("Account not found: $accountKey")
            )

        call.respond(HttpStatusCode.OK, account)
    }
}

// ─── GET /inbox/events/{eventId}  /  POST /inbox/process ────────────────────

fun Route.eventRoutes(eventRepository: EventRepository) {
    get("/inbox/events/{eventId}") {
        val eventId = call.parameters["eventId"]
            ?: return@get call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("Missing eventId")
            )

        val event = eventRepository.findById(eventId)
            ?: return@get call.respond(
                HttpStatusCode.NotFound,
                ErrorResponse("Event not found: $eventId")
            )

        call.respond(HttpStatusCode.OK, event)
    }

    // 선택적 수동 트리거 (비동기 방식 선택 시 활용)
    post("/inbox/process") {
        call.respond(HttpStatusCode.OK, mapOf("message" to "Processing trigger received"))
    }
}
