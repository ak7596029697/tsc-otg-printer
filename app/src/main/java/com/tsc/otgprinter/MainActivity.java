package com.tsc.otgprinter;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.tsc.otgprinter.USB_PERMISSION";
    private static final int PICK_PDF_FILE = 1;
    private static final String PREF_NAME = "ThermalPrinterPref";
    private static final String KEY_PAPER_INDEX = "saved_paper_index";

    private TextView tvFileInfo, tvProgress, tvPageIndicator, tvCurrentPaperSize, tvZoomLevel;
    private EditText etPageRange, etCustomSqid;
    private ImageView ivPreview;
    private Spinner spPaperSize;
    private SeekBar sbZoom;
    private Button btnSelectPdf, btnPrint, btnPrevPage, btnNextPage, btnResetZoom;
    private Uri pdfUri;
    private boolean isImageFile = false; // সিলেক্ট করা ফাইলটি ইমেজ কি না তা বোঝার জন্য
    private UsbManager usbManager;
    private UsbDevice targetDevice;
    private SharedPreferences sharedPreferences;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int totalPdfPages = 0;
    private int currentPreviewPage = 0;
    private int currentZoomPercent = 100;

    // পেপার সাইজের তালিকা (3x5 প্রথমে রাখা হয়েছে)
    private final String[] paperOptions = {
        "3x5 inch (75x125 mm)",
        "4x6 inch (100x150 mm) - Standard",
        "4x4 inch (100x100 mm)",
        "2x4 inch (50x100 mm)",
        "4x2 inch (100x50 mm)"
    };

    // প্রিন্টার ডটস এবং মিলিমিটার মাপ
    private final int[][] paperDimensionsMm = {
        {75, 125},  // 3x5
        {100, 150}, // 4x6
        {100, 100}, // 4x4
        {50, 100},  // 2x4
        {100, 50}   // 4x2
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            mainHandler.post(() -> {
                if (tvProgress != null) {
                    tvProgress.setText("Fatal: " + throwable.getMessage());
                }
                Toast.makeText(getApplicationContext(), "Error: " + throwable.getMessage(), Toast.LENGTH_LONG).show();
            });
        });

        setContentView(R.layout.activity_main);

        tvFileInfo = findViewById(R.id.tvFileInfo);
        tvProgress = findViewById(R.id.tvProgress);
        tvPageIndicator = findViewById(R.id.tvPageIndicator);
        tvCurrentPaperSize = findViewById(R.id.tvCurrentPaperSize);
        tvZoomLevel = findViewById(R.id.tvZoomLevel);
        etPageRange = findViewById(R.id.etPageRange);
        etCustomSqid = findViewById(R.id.etCustomSqid);
        ivPreview = findViewById(R.id.ivPreview);
        spPaperSize = findViewById(R.id.spPaperSize);
        sbZoom = findViewById(R.id.sbZoom);
        btnSelectPdf = findViewById(R.id.btnSelectPdf);
        btnPrint = findViewById(R.id.btnPrint);
        btnPrevPage = findViewById(R.id.btnPrevPage);
        btnNextPage = findViewById(R.id.btnNextPage);
        btnResetZoom = findViewById(R.id.btnResetZoom);

        sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);

        // স্পিনার ড্রপডাউন ও মেমরি সেটআপ
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, paperOptions);
        spPaperSize.setAdapter(adapter);

        // শেষবার সেভ করা সাইজ লোড করা
        int savedIndex = sharedPreferences.getInt(KEY_PAPER_INDEX, 0);
        if (savedIndex >= paperOptions.length) savedIndex = 0;
        spPaperSize.setSelection(savedIndex);
        updateBannerDisplay(savedIndex);

        spPaperSize.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateBannerDisplay(position);

                // মেমরিতে পাকাপাকি সেভ
                SharedPreferences.Editor editor = sharedPreferences.edit();
                editor.putInt(KEY_PAPER_INDEX, position);
                editor.apply();

                // সাইজ বদলালে প্রিভিউ রিফ্রেশ করা
                if (pdfUri != null && totalPdfPages > 0) {
                    renderPreviewPage(currentPreviewPage);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        // জুম স্লাইডার কন্ট্রোল (50% থেকে 130%)
        if (sbZoom != null) {
            sbZoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    currentZoomPercent = 50 + progress;
                    if (tvZoomLevel != null) {
                        tvZoomLevel.setText("Zoom: " + currentZoomPercent + "%");
                    }
                    if (pdfUri != null && totalPdfPages > 0) {
                        renderPreviewPage(currentPreviewPage);
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {}

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {}
            });
        }

        // ১০০% জুম রিসেট বাটন
        if (btnResetZoom != null) {
            btnResetZoom.setOnClickListener(v -> {
                if (sbZoom != null) {
                    sbZoom.setProgress(50);
                }
            });
        }

        // SQID / SKU টাইপ করার সাথে সাথে প্রিভিউ আপডেট হওয়া
        if (etCustomSqid != null) {
            etCustomSqid.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (pdfUri != null && totalPdfPages > 0) {
                        renderPreviewPage(currentPreviewPage);
                    }
                }

                @Override
                public void afterTextChanged(Editable s) {}
            });
        }

        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);

        // PDF এবং Image (JPG, PNG, WEBP) উভয় ফাইল সিলেক্ট করার ব্যবস্থা
        btnSelectPdf.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                String[] mimeTypes = {"application/pdf", "image/*"};
                intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(intent, PICK_PDF_FILE);
            } catch (Exception e) {
                showToast("Picker error: " + e.getMessage());
            }
        });

        btnPrevPage.setOnClickListener(v -> {
            if (currentPreviewPage > 0) {
                currentPreviewPage--;
                renderPreviewPage(currentPreviewPage);
            }
        });

        btnNextPage.setOnClickListener(v -> {
            if (currentPreviewPage < totalPdfPages - 1) {
                currentPreviewPage++;
                renderPreviewPage(currentPreviewPage);
            }
        });

        btnPrint.setOnClickListener(v -> checkUsbAndPrint());

        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
    }

    private void updateBannerDisplay(int index) {
        if (tvCurrentPaperSize != null) {
            tvCurrentPaperSize.setText("Active Label: " + paperOptions[index]);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_PDF_FILE && resultCode == RESULT_OK && data != null) {
            pdfUri = data.getData();
            if (pdfUri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(pdfUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}

                String mimeType = getContentResolver().getType(pdfUri);
                isImageFile = (mimeType != null && mimeType.startsWith("image/"));

                if (isImageFile) {
                    // ইমেজ ফাইল লোড হলে
                    totalPdfPages = 1;
                    currentPreviewPage = 0;
                    renderPreviewPage(0);
                    tvFileInfo.setText("Image Label Loaded! (1 Page)");
                    btnPrint.setEnabled(true);
                } else {
                    // পিডিএফ ফাইল লোড হলে
                    try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(pdfUri, "r")) {
                        if (pfd != null) {
                            PdfRenderer renderer = new PdfRenderer(pfd);
                            totalPdfPages = renderer.getPageCount();
                            renderer.close();

                            currentPreviewPage = 0;
                            renderPreviewPage(currentPreviewPage);

                            tvFileInfo.setText("PDF Loaded! Total Pages: " + totalPdfPages);
                            btnPrint.setEnabled(true);
                        }
                    } catch (Exception e) {
                        tvFileInfo.setText("File issue: " + e.getMessage());
                    }
                }
            }
        }
    }

    // প্রিভিউতেও সঠিক অনুপাতে ঘোরানো ও জুম করা ছবি দেখানো (PDF এবং Image উভয়ের জন্য)
    private void renderPreviewPage(int pageIndex) {
        if (pdfUri == null || totalPdfPages == 0) return;
        try {
            int selectedIndex = spPaperSize.getSelectedItemPosition();
            int widthMm = paperDimensionsMm[selectedIndex][0];
            int heightMm = paperDimensionsMm[selectedIndex][1];

            // প্রিভিউ স্কেলিং ও জুম
            int previewW = (widthMm * 4);
            int previewH = (heightMm * 4);

            float scaleFactor = currentZoomPercent / 100.0f;
            int scaledW = Math.max(20, (int) (previewW * scaleFactor));
            int scaledH = Math.max(20, (int) (previewH * scaleFactor));

            Bitmap renderedBmp = null;

            if (isImageFile) {
                renderedBmp = renderImageAutoRotated(pdfUri, scaledW, scaledH);
            } else {
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(pdfUri, "r")) {
                    if (pfd != null) {
                        PdfRenderer renderer = new PdfRenderer(pfd);
                        PdfRenderer.Page page = renderer.openPage(pageIndex);
                        renderedBmp = renderPageAutoRotated(page, scaledW, scaledH);
                        page.close();
                        renderer.close();
                    }
                }
            }

            if (renderedBmp != null) {
                // ম্যানুয়াল SQID থাকলে লেবেলের ITEM TYPE ঘরের নিচের ফাঁকা অংশে বসানো
                String customSqid = (etCustomSqid != null) ? etCustomSqid.getText().toString().trim() : "";
                if (!customSqid.isEmpty()) {
                    applyCustomSqidOverlay(renderedBmp, customSqid);
                }

                Bitmap previewCanvasBmp = Bitmap.createBitmap(previewW, previewH, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(previewCanvasBmp);
                canvas.drawColor(Color.WHITE);

                int leftOffset = (previewW - scaledW) / 2;
                int topOffset = (previewH - scaledH) / 2;
                canvas.drawBitmap(renderedBmp, leftOffset, topOffset, null);
                renderedBmp.recycle();

                ivPreview.setImageBitmap(previewCanvasBmp);
                tvPageIndicator.setText("Page " + (pageIndex + 1) + "/" + totalPdfPages);

                btnPrevPage.setEnabled(pageIndex > 0);
                btnNextPage.setEnabled(pageIndex < totalPdfPages - 1);
            }
        } catch (Exception ignored) {}
    }

    // লেবেলের ITEM TYPE কলামে NETTING COVER-এর নিচের ফাঁকা অংশে PDF-এর মতো স্পষ্ট করে SQID / SKU বসানোর মেথড
    private void applyCustomSqidOverlay(Bitmap labelBmp, String sqidText) {
        if (labelBmp == null || sqidText == null || sqidText.isEmpty()) return;
        Canvas canvas = new Canvas(labelBmp);
        int w = labelBmp.getWidth();
        int h = labelBmp.getHeight();

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        // PDF-এর মতো দুই লাইনে ভাগ করা (যেমন: "(BNET-L-P-P)" এবং "(Qty: 1)") যাতে ফন্ট বড় ও স্পষ্ট হয়
        String line1 = sqidText;
        String line2 = "";
        int qtyIdx = sqidText.indexOf("(Qty");
        if (qtyIdx > 0) {
            line1 = sqidText.substring(0, qtyIdx).trim();
            line2 = sqidText.substring(qtyIdx).trim();
        } else if (sqidText.contains(" ") && sqidText.length() > 14) {
            int spaceIdx = sqidText.lastIndexOf(" ");
            line1 = sqidText.substring(0, spaceIdx).trim();
            line2 = sqidText.substring(spaceIdx + 1).trim();
        }

        // ঘরের ভেতরে বড় ও মোটা ফন্ট সাইজ নির্ধারণ
        float maxBoxWidth = w * 0.235f;
        float textSize = w * 0.032f;
        paint.setTextSize(textSize);

        String longestLine = (line1.length() >= line2.length()) ? line1 : line2;
        while (paint.measureText(longestLine) > maxBoxWidth && textSize > 7f) {
            textSize -= 0.5f;
            paint.setTextSize(textSize);
        }

        // ITEM TYPE কলামের বাম প্রান্ত (৭২.৮%) এবং NETTING COVER-এর নিচের ফাঁকা অংশ (৭৩.২%)
        float posX = w * 0.728f;
        float posY1 = h * 0.732f;
        canvas.drawText(line1, posX, posY1, paint);

        if (!line2.isEmpty()) {
            float posY2 = posY1 + (textSize * 1.22f);
            canvas.drawText(line2, posX, posY2, paint);
        }
    }

    // ইমেজ ফাইল লোড করে ল্যান্ডস্কেপ হলে অটোমেটিক ৯০ ডিগ্রি ঘুরিয়ে খাড়া করার মেথড
    private Bitmap renderImageAutoRotated(Uri imageUri, int targetW, int targetH) {
        try (InputStream is = getContentResolver().openInputStream(imageUri)) {
            if (is == null) return null;
            Bitmap rawBmp = BitmapFactory.decodeStream(is);
            if (rawBmp == null) return null;

            int iw = rawBmp.getWidth();
            int ih = rawBmp.getHeight();
            boolean isLandscape = iw > ih;

            Bitmap orientedBmp = rawBmp;
            if (isLandscape) {
                Matrix matrix = new Matrix();
                matrix.postRotate(90);
                orientedBmp = Bitmap.createBitmap(rawBmp, 0, 0, iw, ih, matrix, true);
                rawBmp.recycle();
            }

            Bitmap scaledBmp = Bitmap.createScaledBitmap(orientedBmp, targetW, targetH, true);
            if (scaledBmp != orientedBmp) {
                orientedBmp.recycle();
            }
            return scaledBmp;
        } catch (Exception e) {
            return null;
        }
    }

    // পেজ যদি ল্যান্ডস্কেপ (Meesho) হয় তবে অটোমেটিক ৯০ ডিগ্রি ঘুরিয়ে নিখুঁত খাড়া করার মেথড
    private Bitmap renderPageAutoRotated(PdfRenderer.Page page, int targetW, int targetH) {
        int pw = page.getWidth();
        int ph = page.getHeight();
        boolean isLandscape = pw > ph;

        int rw = isLandscape ? targetH : targetW;
        int rh = isLandscape ? targetW : targetH;

        Bitmap tempBmp = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(tempBmp);
        canvas.drawColor(Color.WHITE);
        page.render(tempBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);

        if (isLandscape) {
            Matrix matrix = new Matrix();
            matrix.postRotate(90);
            Bitmap rotatedBmp = Bitmap.createBitmap(tempBmp, 0, 0, tempBmp.getWidth(), tempBmp.getHeight(), matrix, true);
            tempBmp.recycle();
            return rotatedBmp;
        }

        return tempBmp;
    }

    private void checkUsbAndPrint() {
        try {
            if (pdfUri == null) {
                showToast("Select a PDF or Image first!");
                return;
            }

            HashMap<String, UsbDevice> deviceList = usbManager.getDeviceList();
            targetDevice = null;

            if (deviceList != null && !deviceList.isEmpty()) {
                for (UsbDevice device : deviceList.values()) {
                    targetDevice = device;
                    break;
                }
            }

            if (targetDevice == null) {
                showToast("No OTG Printer detected! Check cable.");
                return;
            }

            if (usbManager.hasPermission(targetDevice)) {
                runBackgroundPrint();
            } else {
                Intent intent = new Intent(ACTION_USB_PERMISSION);
                intent.setPackage(getPackageName());

                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }

                PendingIntent permissionIntent = PendingIntent.getBroadcast(this, 0, intent, flags);
                usbManager.requestPermission(targetDevice, permissionIntent);
            }
        } catch (Exception e) {
            updateStatus("Check Error: " + e.getMessage());
        }
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            try {
                if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                    synchronized (this) {
                        UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                        if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) {
                            runBackgroundPrint();
                        } else {
                            showToast("Permission Denied for USB!");
                        }
                    }
                }
            } catch (Exception e) {
                updateStatus("Permission Error: " + e.getMessage());
            }
        }
    };

    private void runBackgroundPrint() {
        btnPrint.setEnabled(false);
        updateStatus("Starting print engine...");

        int selectedIndex = spPaperSize.getSelectedItemPosition();
        int widthMm = paperDimensionsMm[selectedIndex][0];
        int heightMm = paperDimensionsMm[selectedIndex][1];

        // 203 DPI: 1 mm = 8 dots
        final int targetWidth = widthMm * 8;
        final int targetHeight = (int) (heightMm * 7.4);
        final int finalCanvasHeight = heightMm * 8;
        final float scaleFactor = currentZoomPercent / 100.0f;

        // জুম স্কেল অনুযায়ী লেবেলের প্রিন্ট সাইজ
        final int scaledWidth = Math.max(40, (int) (targetWidth * scaleFactor));
        final int scaledHeight = Math.max(40, (int) (targetHeight * scaleFactor));

        final String customSqid = (etCustomSqid != null) ? etCustomSqid.getText().toString().trim() : "";
        final String sizeCmd = "SIZE " + widthMm + " mm, " + heightMm + " mm\n";

        new Thread(() -> {
            ParcelFileDescriptor pfd = null;
            PdfRenderer renderer = null;
            UsbDeviceConnection connection = null;

            try {
                int total = 1;
                if (!isImageFile) {
                    pfd = getContentResolver().openFileDescriptor(pdfUri, "r");
                    if (pfd == null) throw new Exception("Cannot access PDF descriptor");
                    renderer = new PdfRenderer(pfd);
                    total = renderer.getPageCount();
                }

                List<Integer> pagesToPrint = parsePageSelection(etPageRange.getText().toString().trim(), total);

                UsbInterface usbInterface = null;
                UsbEndpoint endpointOut = null;

                for (int i = 0; i < targetDevice.getInterfaceCount(); i++) {
                    UsbInterface uif = targetDevice.getInterface(i);
                    for (int j = 0; j < uif.getEndpointCount(); j++) {
                        UsbEndpoint ep = uif.getEndpoint(j);
                        if (ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                            usbInterface = uif;
                            endpointOut = ep;
                            break;
                        }
                    }
                    if (endpointOut != null) break;
                }

                if (usbInterface == null || endpointOut == null) {
                    throw new Exception("Printer OUT endpoint not recognized!");
                }

                connection = usbManager.openDevice(targetDevice);
                if (connection == null) {
                    throw new Exception("USB Connection failed to open.");
                }

                boolean claimed = connection.claimInterface(usbInterface, true);
                if (!claimed) {
                    throw new Exception("Could not claim USB printer interface.");
                }

                for (int pageIdx : pagesToPrint) {
                    final int currPage = pageIdx + 1;
                    updateStatus("Sending page " + currPage + " (" + currentZoomPercent + "%)...");

                    Bitmap labelBitmap;
                    if (isImageFile) {
                        labelBitmap = renderImageAutoRotated(pdfUri, scaledWidth, scaledHeight);
                        if (labelBitmap == null) throw new Exception("Cannot decode image file!");
                    } else {
                        PdfRenderer.Page page = renderer.openPage(pageIdx);
                        labelBitmap = renderPageAutoRotated(page, scaledWidth, scaledHeight);
                        page.close();
                    }

                    // ম্যানুয়াল SQID থাকলে প্রিন্ট বিটম্যাপের ওপর নিখুঁত পজিশনে বসানো
                    if (!customSqid.isEmpty()) {
                        applyCustomSqidOverlay(labelBitmap, customSqid);
                    }

                    Bitmap printCanvas = Bitmap.createBitmap(targetWidth, finalCanvasHeight, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(printCanvas);
                    canvas.drawColor(Color.WHITE);

                    // জুম করা লেবেল মাঝখানে বসানো ও টপ মার্জিন অ্যাডজাস্ট
                    int leftOffset = (targetWidth - scaledWidth) / 2;
                    int topOffset = (finalCanvasHeight - scaledHeight) / 3;
                    if (topOffset < 0) topOffset = 0;
                    canvas.drawBitmap(labelBitmap, leftOffset, topOffset, null);
                    labelBitmap.recycle();

                    // কাগজের একদম নিচে ৩ মিমি ওপরে মার্জিনে পেজ নম্বর প্রিন্ট (যেমন: Pg: 1/15)
                    Paint pageNumPaint = new Paint();
                    pageNumPaint.setColor(Color.BLACK);
                    pageNumPaint.setTextSize(20);
                    pageNumPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    pageNumPaint.setTextAlign(Paint.Align.RIGHT);

                    String pageText = "Pg: " + currPage + "/" + total;
                    canvas.drawText(pageText, targetWidth - 25, finalCanvasHeight - 36, pageNumPaint);

                    byte[] tsplCommands = buildTsplBitmapCommand(printCanvas, sizeCmd);
                    printCanvas.recycle();

                    int offset = 0;
                    int chunkSize = 4096;
                    while (offset < tsplCommands.length) {
                        int len = Math.min(chunkSize, tsplCommands.length - offset);
                        int res = connection.bulkTransfer(endpointOut, tsplCommands, offset, len, 5000);
                        if (res < 0) {
                            throw new Exception("USB Transfer error at block offset: " + offset);
                        }
                        offset += res;
                    }
                }

                updateStatus("Printed successfully!");
                showToast("Done! Printed successfully.");

            } catch (Throwable e) {
                updateStatus("Error: " + e.getMessage());
                showToast("Failed: " + e.getMessage());
            } finally {
                try { if (connection != null) connection.close(); } catch (Exception ignored) {}
                try { if (renderer != null) renderer.close(); } catch (Exception ignored) {}
                try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
                mainHandler.post(() -> btnPrint.setEnabled(true));
            }
        }).start();
    }

    private void updateStatus(String msg) {
        mainHandler.post(() -> {
            if (tvProgress != null) tvProgress.setText(msg);
        });
    }

    private void showToast(String msg) {
        mainHandler.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
    }

    private List<Integer> parsePageSelection(String input, int total) {
        List<Integer> list = new ArrayList<>();
        if (input == null || input.isEmpty()) {
            for (int i = 0; i < total; i++) list.add(i);
            return list;
        }

        try {
            if (input.contains("-")) {
                String[] parts = input.split("-");
                int start = Math.max(1, Integer.parseInt(parts[0].trim()));
                int end = Math.min(total, Integer.parseInt(parts[1].trim()));
                for (int i = start; i <= end; i++) list.add(i - 1);
            } else {
                int p = Integer.parseInt(input);
                if (p >= 1 && p <= total) list.add(p - 1);
            }
        } catch (Exception e) {
            for (int i = 0; i < total; i++) list.add(i);
        }
        return list;
    }

    private byte[] buildTsplBitmapCommand(Bitmap bitmap, String sizeCommand) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int widthBytes = (width + 7) / 8;

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            String init = sizeCommand + "GAP 3 mm, 0 mm\nDIRECTION 1\nCLS\nBITMAP 0,0," + widthBytes + "," + height + ",0,";
            baos.write(init.getBytes());

            for (int y = 0; y < height; y++) {
                for (int x = 0; x < widthBytes; x++) {
                    int b = 0;
                    for (int bit = 0; bit < 8; bit++) {
                        int pixelX = x * 8 + bit;
                        if (pixelX < width) {
                            int pixel = bitmap.getPixel(pixelX, y);
                            int luminance = (int) (0.299 * ((pixel >> 16) & 0xFF) + 0.587 * ((pixel >> 8) & 0xFF) + 0.114 * (pixel & 0xFF));
                            if (luminance >= 128) {
                                b |= (1 << (7 - bit));
                            }
                        }
                    }
                    baos.write(b);
                }
            }
            baos.write("\nPRINT 1,1\n".getBytes());
        } catch (Exception ignored) {}
        return baos.toByteArray();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
    }
}
