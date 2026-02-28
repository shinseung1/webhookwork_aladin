package com.webhook

import com.webhook.database.DatabaseConfig
import com.webhook.repository.AccountRepository
import com.webhook.repository.EventRepository
import com.webhook.routing.accountRoutes
import com.webhook.routing.eventRoutes
import com.webhook.routing.webhookRoutes
import com.webhook.service.EventProcessorService
import com.webhook.service.SignatureService
import com.webhook.service.WebhookService
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val dbUrl = System.getenv("DB_URL") ?: "jdbc:sqlite:webhook.db"
    val secret = System.getenv("WEBHOOK_SECRET") ?: "default_secret"

    embeddedServer(Netty, port = port) {
        configureApplication(dbUrl, secret)
    }.start(wait = true)
}

fun Application.configureApplication(dbUrl: String, webhookSecret: String) {
    install(ContentNegotiation) {
        json(Json { prettyPrint = false; ignoreUnknownKeys = true })
    }

    val db = DatabaseConfig(dbUrl)
    val accountRepo = AccountRepository(db)
    val eventRepo = EventRepository(db)
    val signatureService = SignatureService()
    val processorService = EventProcessorService(accountRepo, eventRepo)
    val webhookService = WebhookService(signatureService, eventRepo, processorService, webhookSecret)

    routing {
        webhookRoutes(webhookService)
        accountRoutes(accountRepo)
        eventRoutes(eventRepo)
    }
}
