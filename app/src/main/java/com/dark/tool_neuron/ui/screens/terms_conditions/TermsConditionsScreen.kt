package com.dark.tool_neuron.ui.screens.terms_conditions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.dark.tool_neuron.ui.icons.TnIcons
import com.dark.tool_neuron.ui.theme.LocalDimens
import com.dark.tool_neuron.ui.theme.Motion
import kotlinx.coroutines.delay

private const val PRIVACY_POLICY_URL = "https://tool-neuron.vercel.app/privacy.html"
private const val TERMS_URL = "https://tool-neuron.vercel.app/terms.html"

private data class LegalBlock(val heading: String, val paragraphs: List<String>)

private val PRIVACY_BLOCKS = listOf(
    LegalBlock(
        heading = "Data we do not collect",
        paragraphs = listOf(
            "We do not collect, receive, sell, rent, or share your personal data. There are no analytics, advertising, tracking, or automatic crash-reporting SDKs. Crash and error diagnostics stay on your device until you choose to export them. There is no sign-in, subscription, or cloud sync.",
        ),
    ),
    LegalBlock(
        heading = "What stays on your device",
        paragraphs = listOf(
            "Downloads, models, chats, RAG documents, generated images, voice transcripts, settings, and diagnostics are stored in the app's private storage on this device.",
            "Chats, RAG documents, settings, and download history are stored in ToolNeuron's encrypted HXS storage using AES-256-GCM or ChaCha20-Poly1305, with keys wrapped by Android Keystore (StrongBox when available, TEE fallback). Downloadable model files and exported images are ordinary files stored where the app or you place them.",
            "Android cloud backup, device-to-device transfer, and adb backup are disabled for app data.",
            "Deleting a chat or document, clearing categories in Storage, uninstalling the app, or triggering the panic or wipe flow removes the corresponding local data. There is no cloud copy and no recovery.",
        ),
    ),
    LegalBlock(
        heading = "Permissions the app uses",
        paragraphs = listOf(
            "Internet and network state: download models and runtimes, browse and download plugins, and run web search when you turn it on.",
            "Microphone (RECORD_AUDIO): requested only after a disclosure when you tap voice input. Audio is captured only while you record, transcribed on-device by the installed speech model, and not saved as an audio file or uploaded.",
            "Notifications and foreground service: show progress for downloads, on-device inference, and the optional local server. No background tracking.",
            "Files and photos: only files and images you pick through Android's system picker.",
            "No contacts, location, camera, phone state, or broad storage permissions are requested.",
        ),
    ),
    LegalBlock(
        heading = "When the app connects to the internet",
        paragraphs = listOf(
            "ToolNeuron contacts the following services directly from your device, only when you use the relevant feature:",
            "Hugging Face (huggingface.co): model search, metadata, model and image runtime downloads, plugin catalog, and plugin downloads.",
            "GitHub releases (github.com/k2-fsa/sherpa-onnx): speech and text-to-speech model downloads.",
            "DuckDuckGo (duckduckgo.com): web search queries and result pages when you enable Web Search or Research.",
            "Websites you open from search results or links.",
            "Remote Server: when you start it, it listens on a port on your local network (Wi-Fi/LAN) over plain HTTP with no TLS, protected by a bearer token. Devices on the same network can reach the loaded model and anything you send through it. Loopback-only mode is available. This traffic is not sent to the developer.",
            "Requests to third-party services go directly from your device and are subject to their privacy policies and logging. No prompts, chats, documents, voice recordings, or generated content are sent to the developer or any developer-run server.",
        ),
    ),
    LegalBlock(
        heading = "Plugins",
        paragraphs = listOf(
            "Plugins are optional mini-apps installed from the public plugin catalog. They run inside the app behind a capability gate and can use only permissions declared in their manifest (such as storage, network, camera, microphone, files, notifications, or clipboard). Check a plugin's permissions before installing it; plugin authors control their own behavior and data practices.",
        ),
    ),
    LegalBlock(
        heading = "Sharing and retention",
        paragraphs = listOf(
            "We do not share data with third parties because we do not collect it. The only off-device transfers are the feature-specific requests listed above, made directly by your device.",
            "Data remains on your device until you delete it in the app or uninstall the app.",
        ),
    ),
    LegalBlock(
        heading = "Security",
        paragraphs = listOf(
            "The app uses hardware-backed Android Keystore keys, authenticated encryption, optional app lock with lockout and wipe, and an optional panic PIN. No security measure is perfect; rooted or compromised devices, malware, or a lost unlocked device can expose local data.",
        ),
    ),
    LegalBlock(
        heading = "Children",
        paragraphs = listOf(
            "ToolNeuron is not directed to children under 13. If you are under 18, use it only with the supervision and consent of a parent or legal guardian.",
        ),
    ),
    LegalBlock(
        heading = "Changes and contact",
        paragraphs = listOf(
            "If this policy changes, the updated date on this page will change. Questions or security reports: siddheshsonar2377@gmail.com or github.com/Siddhesh2377/ToolNeuron.",
        ),
    ),
)

private val TERMS_BLOCKS = listOf(
    LegalBlock(
        heading = "Acceptance of Terms",
        paragraphs = listOf(
            "By downloading, installing, or using ToolNeuron, you agree to these Terms of Use. If you do not agree, uninstall the app and stop using it.",
        ),
    ),
    LegalBlock(
        heading = "Nature of Service",
        paragraphs = listOf(
            "ToolNeuron is an on-device AI assistant. It runs GGUF language models, image generation models, speech models, and plugins locally on your Android device. Network connections happen only for features you choose: model and runtime downloads, plugin catalog and downloads, web search, and the optional local network server.",
        ),
    ),
    LegalBlock(
        heading = "Generated content",
        paragraphs = listOf(
            "You are solely responsible for content you generate and how you use it. AI output can be inaccurate, biased, unsafe, or illegal. Do not rely on it for medical, legal, financial, or safety decisions without independent verification. Do not generate content that violates laws, rights, or these terms, including CSAM, terrorism, harassment, fraud, or non-consensual deepfakes.",
        ),
    ),
    LegalBlock(
        heading = "Third-party models and plugins",
        paragraphs = listOf(
            "Models and plugins come from Hugging Face, GitHub releases, your local storage, or plugin authors. The developer did not create or control them and provides no warranty about their behavior, licenses, or outputs. You are responsible for checking their licenses and permissions.",
        ),
    ),
    LegalBlock(
        heading = "Network and downloads",
        paragraphs = listOf(
            "Model, runtime, and plugin downloads, web searches, and plugin network calls go directly from your device to the relevant third-party service. Network costs, storage costs, and permission to download models are your responsibility.",
        ),
    ),
    LegalBlock(
        heading = "Privacy and security",
        paragraphs = listOf(
            "The Privacy Policy above explains what stays on your device and when the app connects to the internet. Local data is encrypted where supported; you are responsible for securing your device and backups. We are not responsible for data loss, corruption, or unauthorized access on a compromised device.",
        ),
    ),
    LegalBlock(
        heading = "No warranty and limitation of liability",
        paragraphs = listOf(
            "The app is provided as is, without warranties of any kind. To the maximum extent permitted by law, the developer is not liable for any damages arising from your use of the app, generated content, model downloads, device compatibility, or data loss.",
        ),
    ),
    LegalBlock(
        heading = "Age, license, changes",
        paragraphs = listOf(
            "You must be at least 18 years old, or use the app with the supervision and consent of a parent or legal guardian. ToolNeuron is open source under the MIT License. The developer may update these terms; continued use after changes means you accept the updated terms.",
        ),
    ),
    LegalBlock(
        heading = "Governing law and contact",
        paragraphs = listOf(
            "These terms are governed by the laws of India, with exclusive jurisdiction in Mumbai, Maharashtra, India. Contact: siddheshsonar2377@gmail.com.",
        ),
    ),
)

@Composable
fun TermsConditionsScreen(
    innerPadding: PaddingValues,
    onAccept: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val dimens = LocalDimens.current
    val uriHandler = LocalUriHandler.current
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(80); visible = true }

    BackHandler(enabled = onBack != null) { onBack?.invoke() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = dimens.screenPadding),
    ) {
        Spacer(Modifier.height(dimens.spacingXl))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(Motion.entrance()) + slideInVertically(Motion.entrance()) { it / 4 },
        ) {
            Column {
                Icon(
                    imageVector = TnIcons.Shield,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(dimens.spacingLg))
                Text(
                    text = "A few things to read first",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(dimens.spacingXs))
                Text(
                    text = "Plain English. Not lawyer English.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(dimens.spacingXl))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(Motion.entrance()) + slideInVertically(Motion.entrance()) { it / 3 },
        ) {
            Column {
                LegalHeading("Privacy Policy", large = true)
                Caption("Last updated: December 2026")
                Spacer(Modifier.height(dimens.spacingMd))
                PRIVACY_BLOCKS.forEach { block ->
                    LegalBlockContent(block)
                    Spacer(Modifier.height(dimens.spacingMd))
                }
                LinkRow("Read the full Privacy Policy online", PRIVACY_POLICY_URL) {
                    uriHandler.openUri(PRIVACY_POLICY_URL)
                }

                Spacer(Modifier.height(dimens.spacingXl))
                LegalHeading("Terms of Use", large = true)
                Spacer(Modifier.height(dimens.spacingMd))
                TERMS_BLOCKS.forEach { block ->
                    LegalBlockContent(block)
                    Spacer(Modifier.height(dimens.spacingMd))
                }
                LinkRow("Read the full Terms of Use online", TERMS_URL) {
                    uriHandler.openUri(TERMS_URL)
                }
            }
        }

        Spacer(Modifier.height(dimens.spacingXl))
    }
}

@Composable
private fun LegalBlockContent(block: LegalBlock) {
    val dimens = LocalDimens.current
    LegalHeading(block.heading)
    Spacer(Modifier.height(dimens.spacingXs))
    block.paragraphs.forEachIndexed { index, paragraph ->
        Text(
            text = paragraph,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (index != block.paragraphs.lastIndex) {
            Spacer(Modifier.height(dimens.spacingSm))
        }
    }
}

@Composable
private fun LegalHeading(text: String, large: Boolean = false) {
    Text(
        text = text,
        style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun Caption(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LinkRow(label: String, url: String, onClick: () -> Unit) {
    Text(
        text = "$label ($url)",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable(onClick = onClick),
    )
}
