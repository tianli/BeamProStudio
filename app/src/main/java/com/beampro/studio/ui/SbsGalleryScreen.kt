package com.beampro.studio.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class GalleryPhotoItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val dateModifiedSec: Long,
    val bucketName: String,
    val isSbs: Boolean,
)

private enum class GalleryFilter {
    SBS_ONLY,
    ALL,
}

/**
 * Fast, memory-bounded LRU cache + left-eye JPEG region decoder for SBS thumbnails.
 * Decodes only the left half [0..width/2, 0..height] directly from the JPEG stream,
 * completely eliminating the ugly center-seam square crop of Android's system picker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private object LeftEyeThumbLoader {
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(4)

    private val cache = object : LruCache<Long, Bitmap>(24 * 1024) { // 24 MB cap (in KB)
        override fun sizeOf(key: Long, value: Bitmap): Int = maxOf(1, value.allocationByteCount / 1024)
    }

    fun getCached(id: Long): Bitmap? = cache.get(id)

    suspend fun load(context: Context, item: GalleryPhotoItem, targetWidthPx: Int = 420): Bitmap? {
        cache.get(item.id)?.let { return it }
        return withContext(decodeDispatcher) {
            cache.get(item.id)?.let { return@withContext it }
            val bmp = decodeLeftEyeBitmap(context, item, targetWidthPx)
            if (bmp != null) {
                cache.put(item.id, bmp)
            }
            bmp
        }
    }

    private fun createRegionDecoder(stream: InputStream): BitmapRegionDecoder? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(stream)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(stream, false)
        }

    private fun decodeLeftEyeBitmap(context: Context, item: GalleryPhotoItem, targetWidthPx: Int): Bitmap? {
        // Fast path: decode left half directly via BitmapRegionDecoder for SBS photos (and JPEGs)
        val regionBmp = runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { stream ->
                val decoder = createRegionDecoder(stream) ?: return@use null
                try {
                    val w = decoder.width
                    val h = decoder.height
                    if (w <= 0 || h <= 0) return@use null
                    val isSbs = item.isSbs || (w.toFloat() / h.toFloat() >= 2.15f)
                    val region = if (isSbs) Rect(0, 0, w / 2, h) else Rect(0, 0, w, h)
                    val regionW = region.width()
                    var sample = 1
                    while (regionW / (sample * 2) >= targetWidthPx) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    decoder.decodeRegion(region, opts)
                } finally {
                    decoder.recycle()
                }
            }
        }.getOrNull()

        if (regionBmp != null) return regionBmp

        // Fallback for non-JPEG / unsupported formats
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(item.uri, Size(targetWidthPx, targetWidthPx), null)
            } else {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply {
                        inSampleSize = 4
                        inPreferredConfig = Bitmap.Config.RGB_565
                    })
                }
            }
        }.getOrNull()
    }
}

private fun requiredMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
    )
    else -> arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
    )
}

private enum class MediaAccessState {
    NONE,
    PARTIAL,
    FULL,
}

private fun checkMediaAccess(context: Context): MediaAccessState {
    return when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
            val full = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val partial = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            when {
                full -> MediaAccessState.FULL
                partial -> MediaAccessState.PARTIAL
                else -> MediaAccessState.NONE
            }
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED) {
                MediaAccessState.FULL
            } else {
                MediaAccessState.NONE
            }
        }
        else -> {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                MediaAccessState.FULL
            } else {
                MediaAccessState.NONE
            }
        }
    }
}

private suspend fun queryGalleryPhotos(context: Context): List<GalleryPhotoItem> = withContext(Dispatchers.IO) {
    val result = ArrayList<GalleryPhotoItem>(256)
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.WIDTH,
        MediaStore.Images.Media.HEIGHT,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
    )
    val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        projection,
        null,
        null,
        sortOrder,
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
        val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
        val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
        val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
        val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(nameCol) ?: "photo.jpg"
            val w = cursor.getInt(wCol)
            val h = cursor.getInt(hCol)
            val dateSec = cursor.getLong(dateCol)
            val bucket = cursor.getString(bucketCol) ?: ""
            val isSbs = w > 0 && h > 0 && (w.toFloat() / h.toFloat()) >= 2.15f
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            result.add(
                GalleryPhotoItem(
                    id = id,
                    uri = uri,
                    displayName = name,
                    width = w,
                    height = h,
                    dateModifiedSec = dateSec,
                    bucketName = bucket,
                    isSbs = isSbs,
                )
            )
        }
    }
    result
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SbsGalleryScreen(
    onSelectPhoto: (Uri) -> Unit,
    onLaunchSystemPicker: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme

    var accessState by remember { mutableStateOf(checkMediaAccess(context)) }
    var photos by remember { mutableStateOf<List<GalleryPhotoItem>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(GalleryFilter.SBS_ONLY) }
    var initializedFilter by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        accessState = checkMediaAccess(context)
    }

    LaunchedEffect(accessState) {
        if (accessState != MediaAccessState.NONE) {
            isScanning = true
            val list = queryGalleryPhotos(context)
            photos = list
            if (!initializedFilter) {
                filter = if (list.any { it.isSbs }) GalleryFilter.SBS_ONLY else GalleryFilter.ALL
                initializedFilter = true
            }
            isScanning = false
        }
    }

    val sbsCount = remember(photos) { photos.count { it.isSbs } }
    val displayedPhotos = remember(photos, filter) {
        when (filter) {
            GalleryFilter.SBS_ONLY -> photos.filter { it.isSbs }
            GalleryFilter.ALL -> photos
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Open Photo", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Text(
                            text = "Left-eye preview for 3D SBS photos",
                            fontSize = 11.sp,
                            color = cs.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = onLaunchSystemPicker) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("System", fontSize = 13.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = cs.surface,
                    titleContentColor = cs.onSurface,
                )
            )
        },
        containerColor = cs.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (accessState == MediaAccessState.NONE) {
                // Clean permission prompt with instant System Picker fallback
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = cs.surfaceContainer,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.PhotoLibrary,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "Left-Eye 3D Photo Browser",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 17.sp,
                                color = cs.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Grant photo access so BeamPro Studio can display clean left-eye thumbnails of your 3D SBS photos without the middle seam.",
                                fontSize = 13.sp,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = { permissionLauncher.launch(requiredMediaPermissions()) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Allow Photo Access")
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onLaunchSystemPicker,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Use System Picker Instead")
                            }
                        }
                    }
                }
            } else {
                // Filter bar: [3D SBS (N)] [All (M)]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = filter == GalleryFilter.SBS_ONLY,
                        onClick = { filter = GalleryFilter.SBS_ONLY },
                        label = { Text("3D SBS ($sbsCount)", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = filter == GalleryFilter.ALL,
                        onClick = { filter = GalleryFilter.ALL },
                        label = { Text("All Photos (${photos.size})", fontSize = 12.sp) }
                    )
                    Spacer(Modifier.weight(1f))
                    if (accessState == MediaAccessState.PARTIAL) {
                        TextButton(
                            onClick = { permissionLauncher.launch(requiredMediaPermissions()) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Manage Access", fontSize = 11.sp)
                        }
                    }
                }

                when {
                    isScanning -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    displayedPhotos.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = if (filter == GalleryFilter.SBS_ONLY) "No 3D SBS photos found" else "No photos found",
                                    color = cs.onBackground,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 15.sp,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Switch to All Photos or tap System to browse other folders.",
                                    color = cs.onSurfaceVariant,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 148.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(displayedPhotos, key = { it.id }) { item ->
                                SbsPhotoTile(
                                    item = item,
                                    onClick = { onSelectPhoto(item.uri) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SbsPhotoTile(
    item: GalleryPhotoItem,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var bitmap by remember(item.id) { mutableStateOf(LeftEyeThumbLoader.getCached(item.id)) }

    LaunchedEffect(item.id) {
        if (bitmap == null) {
            bitmap = LeftEyeThumbLoader.load(context, item)
        }
    }

    val dateStr = remember(item.dateModifiedSec) {
        if (item.dateModifiedSec > 0L) {
            SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(item.dateModifiedSec * 1000L))
        } else {
            ""
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(cs.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = cs.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }

                if (item.isSbs) {
                    Text(
                        text = "3D · L",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xAA111827))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    text = item.displayName,
                    color = cs.onSurface,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (dateStr.isNotEmpty() || item.bucketName.isNotEmpty()) {
                    Text(
                        text = listOf(dateStr, item.bucketName).filter { it.isNotEmpty() }.joinToString(" · "),
                        color = cs.onSurfaceVariant,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
