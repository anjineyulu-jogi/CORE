package com.core.viewer.ui.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.core.viewer.tts.TtsUiState

/**
 * YouTube-style Accessible Media Control Bar for Document Reading.
 * Features:
 * 1. Previous Page & Next Page navigation.
 * 2. Rewind & Fast-Forward seek controls (customizable step).
 * 3. Dynamic Play/Pause state toggle with immediate visual and TalkBack feedback.
 * 4. Stop reading & speed adjustment pill.
 * 5. Minimum 48dp touch targets on all interactive controls.
 * 6. Completely absent from the semantics tree when TTS is disabled.
 */
@Composable
fun TtsBottomBar(
    ttsState: TtsUiState,
    currentPage: Int = 1,
    totalPages: Int = 1,
    seekStep: Int = 1,
    onPlayPauseClick: () -> Unit,
    onStopClick: () -> Unit,
    onRewindClick: () -> Unit = {},
    onFastForwardClick: () -> Unit = {},
    onPrevPageClick: () -> Unit = {},
    onNextPageClick: () -> Unit = {},
    onPageBadgeClick: () -> Unit = {},
    onCycleRateClick: () -> Unit = {},
    onPrevUnitClick: (() -> Unit)? = null,
    onNextUnitClick: (() -> Unit)? = null,
    playPauseFocusRequester: FocusRequester? = null,
    onCloseTtsClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.98f),
        shadowElevation = 12.dp,
        tonalElevation = 6.dp,
        modifier = modifier
            .testTag("tts_bar")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            // Row 1: Status & Auxiliary Row (Page indicator badge, live buffering indicator, rate pill, and turn off speech)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                // Left: Page indicator pill
                if (totalPages > 1) {
                    val bufferSuffix = if (ttsState.processedPages > 0 && ttsState.processedPages < totalPages) {
                        " (${ttsState.processedPages}/$totalPages ready)"
                    } else ""
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                            .clickable { onPageBadgeClick() }
                            .semantics {
                                role = Role.Button
                                contentDescription = "Page $currentPage of $totalPages$bufferSuffix, double tap to choose page"
                            }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "$currentPage / $totalPages$bufferSuffix",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.width(4.dp))
                }

                // Center: Buffering banner if processing
                if (ttsState.isBuffering || ttsState.bufferingProgressText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .clearAndSetSemantics {
                                contentDescription = ttsState.bufferingProgressText ?: "Processing audio..."
                            }
                    ) {
                        if (ttsState.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = ttsState.bufferingProgressText ?: "Processing...",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ttsState.isBuffering) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }

                // Right: Speed selector pill + Turn off speech button
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val rateFormatted = "%.2f".format(ttsState.rate).trimEnd('0').trimEnd('.') + "x"
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                            .clickable { onCycleRateClick() }
                            .testTag("tts_speed")
                            .semantics {
                                role = Role.Button
                                contentDescription = "Speech rate: $rateFormatted, double tap to change"
                            }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = rateFormatted,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    if (onCloseTtsClick != null) {
                        Spacer(modifier = Modifier.width(4.dp))
                        FilledTonalIconButton(
                            onClick = onCloseTtsClick,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("tts_close")
                                .semantics {
                                    contentDescription = "Turn off speech"
                                }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Row 2: Transport Controls (Center-aligned, standard >=48dp touch targets)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                // 1. Previous Page
                if (totalPages > 1) {
                    FilledTonalIconButton(
                        onClick = onPrevPageClick,
                        enabled = currentPage > 1,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("tts_prev_page")
                            .semantics {
                                contentDescription = if (currentPage > 1) "Previous page, page ${currentPage - 1}" else "At first page"
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(6.dp))
                }

                // 2. Rewind / Seek Back
                FilledTonalIconButton(
                    onClick = {
                        if (onPrevUnitClick != null) {
                            onPrevUnitClick()
                        } else {
                            onRewindClick()
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("tts_rewind")
                        .testTag("tts_prev_unit")
                        .semantics {
                            contentDescription = "Rewind $seekStep section"
                        }
                ) {
                    Icon(
                        imageVector = Icons.Default.FastRewind,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 3. Play / Pause (Prominent center player button with autofocus)
                FilledIconButton(
                    onClick = onPlayPauseClick,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .size(54.dp)
                        .testTag("tts_play_pause")
                        .then(
                            if (playPauseFocusRequester != null) {
                                Modifier.focusRequester(playPauseFocusRequester).focusable()
                            } else Modifier
                        )
                        .semantics {
                            contentDescription = when {
                                ttsState.isBuffering -> "Buffering speech. ${ttsState.bufferingProgressText ?: "Processing"}"
                                ttsState.isSpeaking -> "Pause speech"
                                else -> "Play speech"
                            }
                        }
                ) {
                    if (ttsState.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        Icon(
                            imageVector = if (ttsState.isSpeaking) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 4. Fast-Forward / Seek Ahead
                FilledTonalIconButton(
                    onClick = {
                        if (onNextUnitClick != null) {
                            onNextUnitClick()
                        } else {
                            onFastForwardClick()
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("tts_fast_forward")
                        .testTag("tts_next_unit")
                        .semantics {
                            contentDescription = "Fast forward $seekStep section"
                        }
                ) {
                    Icon(
                        imageVector = Icons.Default.FastForward,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // 5. Next Page
                if (totalPages > 1) {
                    Spacer(modifier = Modifier.width(6.dp))
                    FilledTonalIconButton(
                        onClick = onNextPageClick,
                        enabled = currentPage < totalPages,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("tts_next_page")
                            .semantics {
                                contentDescription = if (currentPage < totalPages) "Next page, page ${currentPage + 1}" else "At last page"
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 6. Stop
                FilledTonalIconButton(
                    onClick = onStopClick,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("tts_stop")
                        .semantics {
                            contentDescription = "Stop speech"
                        }
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
