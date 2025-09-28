import Constant.CREATE_RULE
import Constant.GET_CUSTOMER_DATA
import Constant.ISSUE_INVOICE
import Constant.REPORT_TASK_COMPLETION
import Constant.SEND_EMAIL
import Constant.VOID_INVOICE
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.BooleanNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.github.victools.jsonschema.generator.OptionPreset
import com.github.victools.jsonschema.generator.SchemaGenerator
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder
import com.github.victools.jsonschema.generator.SchemaVersion
import com.github.victools.jsonschema.module.jackson.JacksonModule
import com.github.victools.jsonschema.module.jackson.JacksonOption.ALWAYS_REF_SUBTYPES
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationModule
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationOption.INCLUDE_PATTERN_EXPRESSIONS
import com.github.victools.jsonschema.module.jakarta.validation.JakartaValidationOption.NOT_NULLABLE_FIELD_IS_REQUIRED
import com.github.victools.jsonschema.module.swagger2.Swagger2Module
import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import dev.langchain4j.model.chat.ChatModel
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.request.ResponseFormat
import dev.langchain4j.model.chat.request.ResponseFormatType
import dev.langchain4j.model.chat.request.json.JsonRawSchema
import dev.langchain4j.model.chat.request.json.JsonSchema
import dev.langchain4j.model.openai.OpenAiChatModel
import dev.langchain4j.model.openai.OpenAiChatModelName
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import javax.validation.constraints.Max
import kotlin.math.round


/**
This Kotlin code demonstrates Schema-Guided Reasoning (SGR) with OpenAI. It:

- implements a business agent capable of planning and reasoning
- implements tool calling using only SGR and simple dispatch
- uses with a simple (inexpensive) non-reasoning model for that

To give this agent something to work with, we ask it to help with running
a small business - selling courses to help to achieve AGI faster.

Once this script starts, it will emulate in-memory CRM with invoices,
emails, products and rules. Then it will execute sequentially a set of
tasks (see TASKS below). In order to carry them out, Agent will have to use
tools to issue invoices, create rules, send emails, and a few others.

Read more about SGR: http://abdullin.com/schema-guided-reasoning/

This demo is described in more detail here: https://abdullin.com/schema-guided-reasoning/demo

 **/


data class Product(
    val name: String,
    val price: Double,
)

data class Email(val to: String, val subject: String, val message: String)
data class Rule(val email: String, val rule: String)
data class Invoice(
    val id: String,
    val email: String,
    val file: String,
    val skus: List<String>,
    val discountAmount: Double,
    val discountPercent: Int,
    val total: Double,
    var void: Boolean
)

object DB {
    val rules = mutableListOf<Rule>()
    val invoices = mutableMapOf<String, Invoice>()
    val emails = mutableListOf<Email>()
    val products = mapOf(
        "SKU-205" to Product("AGI 101 Course Personal", 258.0),
        "SKU-210" to Product("AGI 101 Course Team (5 seats)", 1290.0),
        "SKU-220" to Product("Building AGI - online exercises", 315.0),
    )
}

object Constant {
    const val SEND_EMAIL = "send_email"
    const val GET_CUSTOMER_DATA = "get_customer_data"
    const val ISSUE_INVOICE = "issue_invoice"
    const val VOID_INVOICE = "void_invoice"
    const val CREATE_RULE = "remember"
    const val REPORT_TASK_COMPLETION = "report_completion"
}

@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "tool",
    visible = true
)
@JsonSubTypes(
    value = [
        JsonSubTypes.Type(value = SendEmail::class, name = SEND_EMAIL),
        JsonSubTypes.Type(value = GetCustomerData::class, name = GET_CUSTOMER_DATA),
        JsonSubTypes.Type(value = IssueInvoice::class, name = ISSUE_INVOICE),
        JsonSubTypes.Type(value = VoidInvoice::class, name = VOID_INVOICE),
        JsonSubTypes.Type(value = CreateRule::class, name = CREATE_RULE),
        JsonSubTypes.Type(value = ReportTaskCompletion::class, name = REPORT_TASK_COMPLETION),
    ]
)
sealed class BaseModel(

    @JsonIgnore
    val tool: String,
)

data class SendEmail(
    @field:NotNull
    val subject: String,

    @field:NotNull
    val message: String,

    @field:NotNull
    val files: List<String>,

    @field:NotNull
    val recipientEmail: String
) : BaseModel(SEND_EMAIL)

data class GetCustomerData(
    @field:NotNull
    val email: String
) : BaseModel(GET_CUSTOMER_DATA)

data class IssueInvoice(
    @field:NotNull
    val email: String,

    @field:NotNull
    val skus: List<String>,

    @field:Max(50)
    @field:NotNull
    val discountPercent: Int
) : BaseModel(ISSUE_INVOICE)

data class VoidInvoice(
    @field:NotNull
    val invoiceId: String,

    @field:NotNull
    val reason: String
) : BaseModel(VOID_INVOICE)

data class CreateRule(
    @field:NotNull
    val email: String,

    @field:NotNull
    val rule: String
) : BaseModel(CREATE_RULE)

enum class TaskCompletionEnum {
    completed, failed
}

data class ReportTaskCompletion(
    @field:NotNull
    val completedStepsLaconic: List<String>,

    @field:NotNull
    val code: TaskCompletionEnum
) : BaseModel(REPORT_TASK_COMPLETION)

// Функция dispatch с использованием when выражения
fun dispatch(cmd: Any): Any {
    return when (cmd) {
        is SendEmail -> {
            val email = Email(
                to = cmd.recipientEmail,
                subject = cmd.subject,
                message = cmd.message
            )
            DB.emails.add(email)
            email
        }

        is CreateRule -> {
            val rule = Rule(
                email = cmd.email,
                rule = cmd.rule
            )
            DB.rules.add(rule)
            rule
        }

        is GetCustomerData -> {
            val addr = cmd.email
            mapOf(
                "rules" to DB.rules.filter { it.email == addr },
                "invoices" to DB.invoices.filter { it.value.email == addr },
                "emails" to DB.emails.filter { it.to == addr }
            )
        }

        is IssueInvoice -> {
            var total = 0.0
            for (sku in cmd.skus) {
                val product = DB.products[sku] ?: return "Product $sku not found"
                total += product.price
            }

            val discount = round(total * cmd.discountPercent / 100.0)
            val invoiceId = "INV-${DB.invoices.size + 1}"

            val invoice = Invoice(
                id = invoiceId,
                email = cmd.email,
                file = "/invoices/$invoiceId.pdf",
                skus = cmd.skus,
                discountAmount = discount,
                discountPercent = cmd.discountPercent,
                total = total,
                void = false
            )
            DB.invoices[invoiceId] = invoice
            invoice
        }

        is VoidInvoice -> {
            val invoice = DB.invoices[cmd.invoiceId] ?: return "Invoice ${cmd.invoiceId} not found"
            invoice.void = true
            invoice
        }

        else -> throw IllegalArgumentException("Unknown command type: ${cmd::class.simpleName}")
    }
}

val TASKS = listOf(
// 1. this one should create a new rule for sama
    "Rule: address sama@openai.com as 'The SAMA', always give him 5% discount.",
// 2. this should create a rule for elon
    "Rule for elon@x.com: Email his invoices to finance@x.com",
// 3. now, this task should create an invoice for sama that includes one of each
// product. But it should also remember to give discount and address him
// properly
    "sama@openai.com wants one of each product. Email him the invoice",
// 4. Even more tricky - we need to create the invoice for Musk based on the
// invoice of sama, but twice. Plus LLM needs to remeber to use the proper
// email address for invoices - finance@x.com
    "elon@x.com wants 2x of what sama@openai.com got. Send invoice",
// 5. even more tricky. Need to cancel old invoice (we never told LLMs how)
// and issue the new invoice. BUT it should pull the discount from sama and
// triple it. Obviously the model should also remember to send invoice
// not to elon@x.com but to finance@x.com
    "redo last elon@x.com invoice: use 3x discount of sama@openai.com",
// let's demonstrate how the agent can change its plans after discovering new information
// first we plant a new memory
    "Add rule for skynet@y.com - politely reject all requests to buy SKU-220",
// now let's give another task (agent will not have the memory above in the context UNTIL
// it is pulled from memory store)
    "elon@x.com and skynet@y.com wrote emails asking to buy 'Building AGI - online exercises', handle that",
)

data class NextStep(

    @field:NotNull
    val currentState: String,

    @field:Size(min = 1, max = 5)
    @field:NotNull
    val planRemainingStepsBrief: List<String>,

    @field:NotNull
    val taskCompleted: Boolean,

    @field:NotNull
    val function: BaseModel // будет содержать одну из команд
)


// System prompt как расширенное свойство или функция
val systemPrompt: String
    get() = """
        You are a business assistant helping Rinat Abdullin with customer interactions.

        - Clearly report when tasks are done.
        - Always send customers emails after issuing invoices (with invoice attached).
        - Be laconic. Especially in emails
        - No need to wait for payment confirmation before proceeding.
        - Always check customer data before issuing invoices or making changes.

        Products: ${DB.products}
    """.trimIndent()


val mapper = ObjectMapper().registerKotlinModule()

fun modifyAllToolPropertiesInDefs(schema: JsonNode) {
    if (!schema.isObject) return

    val root = schema as ObjectNode

    // Обрабатываем все определения в $defs
    root.get("\$defs")?.takeIf { it.isObject }?.let { defs ->
        defs.properties().forEach { (_, defSchema) ->
            if (defSchema.isObject) {
                addTypeToToolProperty(defSchema as ObjectNode)
            }
        }
    }
}

private fun addTypeToToolProperty(schema: ObjectNode) {
    schema.get("properties")?.takeIf { it.isObject }?.let { properties ->
        (properties as ObjectNode).get("tool")?.takeIf { it.isObject }?.let { tool ->
            (tool as ObjectNode).put("type", "string")
        }
    }
}

fun createResponseSchema(): String {
//    val configBuilder = SchemaGeneratorConfigBuilder(SchemaVersion.DRAFT_2019_09, OptionPreset.PLAIN_JSON)
    val configBuilder = SchemaGeneratorConfigBuilder(
        SchemaVersion.DRAFT_2019_09,
        OptionPreset.PLAIN_JSON
    )
        .with(JakartaValidationModule(INCLUDE_PATTERN_EXPRESSIONS, NOT_NULLABLE_FIELD_IS_REQUIRED))
        .with(Swagger2Module())
        .with(JacksonModule(ALWAYS_REF_SUBTYPES))

    configBuilder
        .forTypesInGeneral()
        .withAdditionalPropertiesResolver { _, _ -> BooleanNode.FALSE }

    val config = configBuilder.build()

    val generator = SchemaGenerator(config)
    val jsonSchema: JsonNode = generator.generateSchema(NextStep::class.java)

    modifyAllToolPropertiesInDefs(jsonSchema)

    return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(jsonSchema)
}

val nextStepSchema = createResponseSchema()


val model: ChatModel = OpenAiChatModel.builder()
    .apiKey(System.getenv("OPENAPI_KEY"))
    .modelName(OpenAiChatModelName.GPT_4_O)
//    .logRequests(true)
//    .logResponses(true)
    .strictJsonSchema(true)
    .responseFormat(
        createResponseSchema()
    )
    .build()

// Основная функция выполнения задач
fun executeTasks() {
    for (task in TASKS) {
        println("\n\n")
        println("$task, Launch agent with task")

        // Лог будет содержать контекст разговора для агента в рамках задачи
        val log = mutableListOf(
            SystemMessage.systemMessage(systemPrompt),
            UserMessage.from(task)
        )

        // Ограничим количество шагов рассуждения 20 для безопасности
        for (i in 0 until 20) {
            val step = "step_${i + 1}"
            println("Planning $step... ")

            // Используем OpenAI API (заглушка)
            val chatResponse = model.chat(
                ChatRequest.builder()
                    .messages(log)
                    .maxOutputTokens(10_000)
                    .responseFormat(
                        ResponseFormat.builder()
                            .type(ResponseFormatType.JSON)
                            .jsonSchema(
                                JsonSchema.builder()
                                    .name("NextStep")
                                    .rootElement(JsonRawSchema.from(nextStepSchema))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )


            val content = chatResponse.aiMessage().text()
            val job = mapper.readValue(content, NextStep::class.java)

            // Если SGR решил завершить, завершаем задачу и выходим из цикла
            if (job.function is ReportTaskCompletion) {
                val report = job.function
                println("agent ${report.code}")
                println("Summary")
                for (s in report.completedStepsLaconic) {
                    println("- $s")
                }
                break
            }

            // Выводим следующий оставшийся шаг (остальные отбрасываем)
            println(job.planRemainingStepsBrief[0])
            println("  ${job.function}")

            // Добавляем запрос инструмента в историю разговора

            log.add(
                AiMessage.builder()
                    .text(job.planRemainingStepsBrief[0])
                    .toolExecutionRequests(
                        listOf(
                            ToolExecutionRequest.builder()
                                .id(step)
                                .name(job.function.tool)
                                .arguments(mapper.writeValueAsString(job.function))
                                .build()
                        )
                    )
                    .build()
            )

            // Выполняем инструмент, отправляя команду в наш обработчик
            val result = dispatch(job.function)
            val txt = if (result is String) result else mapper.writeValueAsString(result)

            // Добавляем результаты обратно в историю разговора
            log.add(ToolExecutionResultMessage.from(step, step, txt))
        }
    }
}

fun main() {
    executeTasks()
}
