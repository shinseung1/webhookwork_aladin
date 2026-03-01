package org.example

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

@Serializable
data class AladinWebhookPayload(
    val eventType: String,
    val itemId: String,
    val itemTitle: String,
    val price: Int,
    val stockStatus: String
)

@Serializable
data class WebhookResponse(
    val status: String,
    val message: String
)

fun Application.configureRoutes() {
    routing {
        webhookRoutes()
    }
}

fun Route.webhookRoutes() {
    route("/webhook") {
        post("/aladin") {
            // 타입 파라미터 'R'을 명시적으로 지정하여 오류 수정
            // 수정 전: val payload = call.receive()
            // 수정 후: val payload = call.receive<AladinWebhookPayload>()
            val payload = call.receive<AladinWebhookPayload>()

            processAladinWebhook(payload)

            // 타입 파라미터 명시적 지정
            call.respond<WebhookResponse>(
                HttpStatusCode.OK,
                WebhookResponse(
                    status = "success",
                    message = "Webhook received for item: ${payload.itemId}"
                )
            )
        }

        get("/health") {
            // 타입 파라미터 명시적 지정
            call.respond<WebhookResponse>(
                HttpStatusCode.OK,
                WebhookResponse(status = "ok", message = "Webhook service is running")
            )
        }
    }
}

private fun processAladinWebhook(payload: AladinWebhookPayload) {
    println("Processing Aladin webhook: eventType=${payload.eventType}, itemId=${payload.itemId}")
}
