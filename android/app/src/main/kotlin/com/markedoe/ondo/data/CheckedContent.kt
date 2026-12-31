package com.markedoe.ondo.data

import com.markedoe.ondo.core.model.AccountInfo
import com.markedoe.ondo.core.model.PlaylistContent
import kotlinx.serialization.Serializable

/**
 * A catalogue downloaded again with the very same titles: [OndoState.content] stays the object it is, so that nothing made from it is
 * made again, and what changed is here: when it was downloaded, and the account's figures. [of]: the [PlaylistContent.fetchedAt]
 * it is about (another catalogue's says nothing of this one). Kept on the device apart from the catalogue, which is not
 * written again.
 */
@Serializable
data class CheckedContent(val of: Long, val fetchedAt: Long, val account: AccountInfo? = null)
