package com.example.baldimodmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {
    private static final int PICK_GAME = 1;
    private static final int PICK_MODS = 2;
    private static final int CREATE_PACK_ZIP = 3;
    private static final int DOWNLOAD_SHARED_PACK = 4;
    private static final String RELEASE_API =
            "https://api.github.com/repos/minty-ruvox/baldi-mod-porter-for-android/releases/latest";
    private static final long MAX_PACK_BYTES = 100L * 1024 * 1024;
    private static final int MAX_RELEASE_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final String KEY_GAME_URI = "game_uri";
    private static final String KEY_GAME_NAME = "game_name";
    private static final String KEY_MODS = "mods";
    private static final String KEY_PACKS = "packs";

    private final Set<String> selectedMods = new HashSet<>();
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private SharedPreferences preferences;
    private LinearLayout content;
    private Uri gameUri;
    private String gameName;
    private String exportPackName;
    private String pendingDownloadName;
    private String pendingDownloadUrl;
    private JSONArray cachedMods;
    private JSONArray cachedPacks;
    private JSONArray sharedPacks = new JSONArray();
    private boolean savedDataInvalid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("baldi-mod-manager", MODE_PRIVATE);
        String savedGameUri = preferences.getString(KEY_GAME_URI, null);
        if (savedGameUri != null) {
            gameUri = Uri.parse(savedGameUri);
            gameName = preferences.getString(KEY_GAME_NAME, "Selected game");
        }

        ScrollView scrollView = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scrollView.addView(content);
        setContentView(scrollView);
        render();
    }

    @Override
    protected void onDestroy() {
        networkExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }

        if (requestCode == PICK_GAME && data.getData() != null) {
            Uri uri = data.getData();
            if (!keepReadPermission(uri, data)) {
                return;
            }
            gameUri = uri;
            gameName = displayName(uri);
            preferences.edit()
                    .putString(KEY_GAME_URI, uri.toString())
                    .putString(KEY_GAME_NAME, gameName)
                    .apply();
            render();
        } else if (requestCode == PICK_MODS) {
            addSelectedModFiles(data);
        } else if (requestCode == CREATE_PACK_ZIP && data.getData() != null) {
            writePackZip(data.getData());
        } else if (requestCode == DOWNLOAD_SHARED_PACK && data.getData() != null) {
            downloadSharedPack(data.getData());
        }
    }

    private void render() {
        cachedMods = readArray(KEY_MODS);
        cachedPacks = readArray(KEY_PACKS);
        content.removeAllViews();

        addText("Baldi Mod Manager", 26, true);
        addText("Plain modpack organizer for use with Winlator.", 15, false);

        addSection("Game");
        addText(gameName == null ? "No game file selected." : gameName, 16, false);
        addButton("Choose game .exe", this::pickGame);
        Button shareButton = addButton("Open/share game with Wine or Winlator", this::shareGame);
        shareButton.setEnabled(gameUri != null);
        addText("If Winlator does not appear in the share menu, open it and use its own file picker.", 14, false);

        addSection("Mods");
        addText("Select individual mod files. Folder-based mods may need their own install steps.", 14, false);
        addButton("Add mod files", this::pickMods);
        if (cachedMods.length() == 0) {
            addText("No mod files added yet.", 15, false);
        }
        for (int i = 0; i < cachedMods.length(); i++) {
            JSONObject mod = cachedMods.optJSONObject(i);
            if (mod == null) {
                continue;
            }
            String uri = mod.optString("uri", "");
            CheckBox checkBox = new CheckBox(this);
            checkBox.setText(mod.optString("name", "Mod file"));
            checkBox.setTextSize(15);
            checkBox.setChecked(selectedMods.contains(uri));
            checkBox.setOnCheckedChangeListener((button, checked) -> {
                if (checked) {
                    selectedMods.add(uri);
                } else {
                    selectedMods.remove(uri);
                }
            });
            content.addView(checkBox);
        }
        Button createPackButton = addButton("Create modpack from selected files", this::createPack);
        createPackButton.setEnabled(!savedDataInvalid);

        addSection("Saved modpacks");
        addText("Export makes a ZIP of the selected files; it does not install or patch them.", 14, false);
        if (cachedPacks.length() == 0) {
            addText("No modpacks saved yet.", 15, false);
        }
        for (int i = 0; i < cachedPacks.length(); i++) {
            JSONObject pack = cachedPacks.optJSONObject(i);
            if (pack == null) {
                continue;
            }
            String name = pack.optString("name", "Modpack");
            JSONArray files = pack.optJSONArray("files");
            int count = files == null ? 0 : files.length();
            addText(name + " (" + count + " files)", 16, true);
            Button exportButton = addButton("Export " + name + " as ZIP", () -> choosePackZip(name));
            exportButton.setEnabled(!savedDataInvalid && count > 0);
        }

        addSection("Shared modpacks");
        addText("Public ZIPs attached to this project's latest GitHub Release.", 14, false);
        addButton("Load shared modpacks", this::loadSharedPacks);
        if (sharedPacks.length() == 0) {
            addText("Load the release list to see available ZIP packs.", 14, false);
        }
        for (int i = 0; i < sharedPacks.length(); i++) {
            JSONObject asset = sharedPacks.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            String downloadUrl = asset.optString("browser_download_url", "");
            long size = asset.optLong("size", -1);
            if (name.isEmpty() || downloadUrl.isEmpty()) {
                continue;
            }
            addText(name + " (" + formatBytes(size) + ")", 15, false);
            Button downloadButton = addButton("Download " + name,
                    () -> chooseSharedPackDestination(name, downloadUrl, size));
            downloadButton.setEnabled(size >= 0 && size <= MAX_PACK_BYTES);
        }

        addSection("Touch controls");
        addText("Change movement and button mappings in Winlator's built-in touch-control editor. This organizer cannot change another app's controls.", 14, false);

        if (savedDataInvalid) {
            addText("Saved mod data could not be read. The app has disabled pack changes to avoid overwriting it.", 14, true);
        }
    }

    private void pickGame() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/x-msdownload", "application/octet-stream"});
        startActivityForResult(intent, PICK_GAME);
    }

    private void pickMods() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_MODS);
    }

    private void addSelectedModFiles(Intent data) {
        cachedMods = readArray(KEY_MODS);
        if (savedDataInvalid) {
            return;
        }

        boolean failed = false;
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                Uri uri = data.getClipData().getItemAt(i).getUri();
                failed |= !addMod(uri, data);
                if (failed) {
                    break;
                }
            }
        } else if (data.getData() != null) {
            failed = !addMod(data.getData(), data);
        }

        if (!failed) {
            preferences.edit().putString(KEY_MODS, cachedMods.toString()).apply();
        }
        render();
    }

    private boolean addMod(Uri uri, Intent result) {
        if (!keepReadPermission(uri, result)) {
            return false;
        }
        for (int i = 0; i < cachedMods.length(); i++) {
            JSONObject existing = cachedMods.optJSONObject(i);
            if (existing != null && uri.toString().equals(existing.optString("uri"))) {
                return true;
            }
        }
        JSONObject mod = new JSONObject();
        try {
            mod.put("uri", uri.toString());
            mod.put("name", displayName(uri));
            cachedMods.put(mod);
            return true;
        } catch (JSONException e) {
            showError("Could not save the selected mod: " + e.getMessage());
            return false;
        }
    }

    private void createPack() {
        if (savedDataInvalid) {
            return;
        }
        if (selectedMods.isEmpty()) {
            showError("Select at least one mod file first.");
            return;
        }

        EditText nameInput = new EditText(this);
        nameInput.setHint("Modpack name");
        new AlertDialog.Builder(this)
                .setTitle("Create modpack")
                .setView(nameInput)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (dialog, which) -> savePack(nameInput.getText().toString().trim()))
                .show();
    }

    private void savePack(String name) {
        if (name.isEmpty()) {
            showError("Enter a name for the modpack.");
            return;
        }
        JSONArray files = new JSONArray();
        for (int i = 0; i < cachedMods.length(); i++) {
            JSONObject mod = cachedMods.optJSONObject(i);
            if (mod != null && selectedMods.contains(mod.optString("uri"))) {
                files.put(mod);
            }
        }

        JSONObject pack = new JSONObject();
        try {
            pack.put("name", name);
            pack.put("files", files);
            cachedPacks.put(pack);
            preferences.edit().putString(KEY_PACKS, cachedPacks.toString()).apply();
            selectedMods.clear();
            render();
        } catch (JSONException e) {
            showError("Could not save the modpack: " + e.getMessage());
        }
    }

    private void choosePackZip(String name) {
        exportPackName = name;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(name) + ".zip");
        startActivityForResult(intent, CREATE_PACK_ZIP);
    }

    private void writePackZip(Uri destination) {
        JSONObject pack = findPack(exportPackName);
        JSONArray files = pack == null ? null : pack.optJSONArray("files");
        if (files == null) {
            showError("The selected modpack could not be found.");
            return;
        }

        try (OutputStream output = getContentResolver().openOutputStream(destination);
             ZipOutputStream zip = output == null ? null : new ZipOutputStream(output)) {
            if (zip == null) {
                showError("Could not create the ZIP file.");
                return;
            }
            Set<String> entryNames = new HashSet<>();
            byte[] buffer = new byte[8192];
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.optJSONObject(i);
                if (file == null) {
                    continue;
                }
                Uri uri = Uri.parse(file.optString("uri"));
                String name = safeFileName(file.optString("name", "mod-" + (i + 1)));
                String uniqueName = uniqueEntryName(name, entryNames);
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        showError("Could not read " + name + ".");
                        return;
                    }
                    zip.putNextEntry(new ZipEntry(uniqueName));
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        zip.write(buffer, 0, read);
                    }
                    zip.closeEntry();
                }
            }
            showMessage("Exported " + exportPackName + " as a ZIP.");
        } catch (IOException e) {
            showError("Could not export the modpack: " + e.getMessage());
        } catch (SecurityException e) {
            showError("Android no longer grants access to one of these files: " + e.getMessage());
        }
    }

    private void loadSharedPacks() {
        showMessage("Loading public modpacks from GitHub...");
        networkExecutor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(RELEASE_API).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");

                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                    throw new IOException("The public GitHub Release has not been created yet.");
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("GitHub returned HTTP " + status + ".");
                }

                JSONObject release = new JSONObject(readResponse(connection.getInputStream()));
                JSONArray assets = release.optJSONArray("assets");
                if (assets == null) {
                    throw new IOException("GitHub returned a release without an asset list.");
                }
                JSONArray zipAssets = new JSONArray();
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                        zipAssets.put(asset);
                    }
                }

                JSONArray result = zipAssets;
                runOnUiThread(() -> {
                    sharedPacks = result;
                    render();
                    showMessage(result.length() == 0
                            ? "No modpack ZIPs are attached to the latest release."
                            : "Loaded " + result.length() + " shared modpack(s).");
                });
            } catch (IOException | JSONException e) {
                runOnUiThread(() -> showError("Could not load shared modpacks: " + e.getMessage()));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    private void chooseSharedPackDestination(String name, String downloadUrl, long size) {
        if (size < 0 || size > MAX_PACK_BYTES) {
            showError("This ZIP is too large to download in the app.");
            return;
        }
        Uri url = Uri.parse(downloadUrl);
        if (!"https".equalsIgnoreCase(url.getScheme())
                || !"github.com".equalsIgnoreCase(url.getHost())) {
            showError("GitHub returned an unexpected download link.");
            return;
        }
        pendingDownloadName = safeFileName(name);
        pendingDownloadUrl = downloadUrl;

        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, pendingDownloadName);
        startActivityForResult(intent, DOWNLOAD_SHARED_PACK);
    }

    private void downloadSharedPack(Uri destination) {
        String name = pendingDownloadName;
        String downloadUrl = pendingDownloadUrl;
        pendingDownloadName = null;
        pendingDownloadUrl = null;
        if (name == null || downloadUrl == null) {
            showError("The selected download is no longer available. Load the pack list again.");
            return;
        }

        networkExecutor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(downloadUrl).openConnection();
                connection.setInstanceFollowRedirects(true);
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Accept", "application/octet-stream");
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("GitHub returned HTTP " + status + ".");
                }
                long contentLength = connection.getContentLengthLong();
                if (contentLength > MAX_PACK_BYTES) {
                    throw new IOException("This ZIP is too large to download in the app.");
                }

                long total = 0;
                byte[] buffer = new byte[8192];
                try (InputStream input = connection.getInputStream()) {
                    OutputStream output = getContentResolver().openOutputStream(destination);
                    if (output == null) {
                        throw new IOException("Android could not create the destination file.");
                    }
                    try (OutputStream file = output) {
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            total += read;
                            if (total > MAX_PACK_BYTES) {
                                throw new IOException("The ZIP exceeded the download size limit.");
                            }
                            file.write(buffer, 0, read);
                        }
                    }
                }
                if (contentLength >= 0 && total != contentLength) {
                    throw new IOException("The download was incomplete. Please try again.");
                }
                runOnUiThread(() -> showMessage("Saved " + name + "."));
            } catch (IOException | SecurityException e) {
                runOnUiThread(() -> showError("Could not download " + name + ": " + e.getMessage()));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    private String readResponse(InputStream input) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RELEASE_RESPONSE_BYTES) {
                    throw new IOException("The GitHub release response was too large.");
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private String formatBytes(long bytes) {
        if (bytes < 0) {
            return "unknown size";
        }
        if (bytes < 1024 * 1024) {
            return (bytes / 1024) + " KB";
        }
        return (bytes / (1024 * 1024)) + " MB";
    }

    private JSONObject findPack(String name) {
        for (int i = 0; i < cachedPacks.length(); i++) {
            JSONObject pack = cachedPacks.optJSONObject(i);
            if (pack != null && name.equals(pack.optString("name"))) {
                return pack;
            }
        }
        return null;
    }

    private void shareGame() {
        if (gameUri == null) {
            showError("Choose the game .exe first.");
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("application/octet-stream");
        share.putExtra(Intent.EXTRA_STREAM, gameUri);
        share.setClipData(ClipData.newUri(getContentResolver(), gameName, gameUri));
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(share, "Open game with"));
        } catch (ActivityNotFoundException e) {
            showError("No app can receive this file. Open Winlator and use its file picker instead.");
        }
    }

    private boolean keepReadPermission(Uri uri, Intent result) {
        int readPermission = result.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (readPermission == 0) {
            showError("Android did not grant read access to this file.");
            return false;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, readPermission);
            return true;
        } catch (SecurityException e) {
            showError("Android did not grant access to this file: " + e.getMessage());
            return false;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String name = cursor.getString(column);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        }
        String segment = uri.getLastPathSegment();
        return segment == null || segment.isEmpty() ? "Selected file" : segment;
    }

    private JSONArray readArray(String key) {
        String value = preferences.getString(key, "[]");
        try {
            return new JSONArray(value);
        } catch (JSONException e) {
            savedDataInvalid = true;
            showError("Saved mod data is invalid: " + e.getMessage());
            return new JSONArray();
        }
    }

    private String uniqueEntryName(String name, Set<String> names) {
        String candidate = name;
        int suffix = 2;
        while (!names.add(candidate)) {
            int dot = name.lastIndexOf('.');
            candidate = dot > 0
                    ? name.substring(0, dot) + "-" + suffix + name.substring(dot)
                    : name + "-" + suffix;
            suffix++;
        }
        return candidate;
    }

    private String safeFileName(String value) {
        StringBuilder safeName = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            safeName.append(character == '/' || character == '\\' || Character.isISOControl(character)
                    ? '_'
                    : character);
        }
        String safe = safeName.toString().trim();
        return safe.isEmpty() ? "mod" : safe;
    }

    private Button addButton(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        content.addView(button, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return button;
    }

    private void addSection(String title) {
        TextView text = new TextView(this);
        text.setText(title);
        text.setTextSize(20);
        text.setTypeface(null, android.graphics.Typeface.BOLD);
        text.setPadding(0, dp(22), 0, dp(5));
        content.addView(text);
    }

    private void addText(String value, int size, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        if (bold) {
            text.setTypeface(null, android.graphics.Typeface.BOLD);
        }
        text.setPadding(0, dp(4), 0, dp(4));
        content.addView(text);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showMessage(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
