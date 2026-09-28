package com.core.app.crash

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * In-App Bug & Crash Report Creator dialog.
 * Enables users to submit bug descriptions, attaching full device diagnostics
 * and dispatching directly to Firebase Firestore.
 */
@Composable
fun BugReportDialog(
    onDismissRequest: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var bugDescription by remember { mutableStateOf("") }
    var userContact by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        icon = {
            Icon(
                imageVector = Icons.Default.BugReport,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Report a Bug / Feedback",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Describe what happened or what could be improved. Anonymous device & memory diagnostics will automatically be attached to help resolve issues quickly.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = bugDescription,
                    onValueChange = { bugDescription = it },
                    placeholder = { Text("e.g. When scrolling rapidly in document X, the page jumped...") },
                    label = { Text("Issue Description *") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(115.dp),
                    shape = RoundedCornerShape(10.dp),
                    maxLines = 4,
                    enabled = !isSubmitting
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = userContact,
                    onValueChange = { userContact = it },
                    placeholder = { Text("e.g. yourname@example.com") },
                    label = { Text("Your Email or Contact (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    enabled = !isSubmitting
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Direct Support: support@coreaccessible.org\nGitHub: github.com/core-accessible/core-reader",
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (bugDescription.isBlank()) return@Button
                    isSubmitting = true
                    coroutineScope.launch {
                        val report = FirebaseCrashReporter.createReport(
                            context = context,
                            userNotes = bugDescription.trim(),
                            userContact = userContact.trim().ifEmpty { null },
                            screenContext = "UserBugReportModal",
                            isManualReport = true
                        )
                        FirebaseCrashReporter.saveReportToDisk(context, report)
                        val uploaded = FirebaseCrashReporter.uploadReportToFirebase(report)
                        isSubmitting = false
                        if (uploaded) {
                            Toast.makeText(context, "Bug report sent to Firebase! Thank you.", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Report saved locally. Will sync with Firebase when online.", Toast.LENGTH_LONG).show()
                        }
                        onDismissRequest()
                    }
                },
                enabled = bugDescription.isNotBlank() && !isSubmitting
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Submit Report")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest, enabled = !isSubmitting) {
                Text("Cancel")
            }
        }
    )
}
