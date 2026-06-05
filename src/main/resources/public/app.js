document.addEventListener('DOMContentLoaded', () => {
    const uploadZone = document.getElementById('upload-zone');
    const uploadSection = document.getElementById('upload-section');
    const fileInput = document.getElementById('file-input');
    const processingState = document.getElementById('processing-state');
    const processingName = processingState.querySelector('.proc-name');
    const resultsSection = document.getElementById('results-section');
    const outputCode = document.getElementById('output-code');
    const outputRaw = document.getElementById('output-raw');
    const outputRendered = document.getElementById('output-rendered');
    const viewToggle = document.getElementById('view-toggle');
    const formatRadios = document.querySelectorAll('input[name="format"]');
    const ocrModeRadios = document.querySelectorAll('input[name="ocrMode"]');
    const ocrLanguageInput = document.getElementById('ocr-language');
    const formatDescription = document.getElementById('format-description');
    const stepUpload = document.getElementById('step-upload');
    const stepReview = document.getElementById('step-review');
    const stepDownload = document.getElementById('step-download');
    const errorToast = document.getElementById('error-toast');
    const errorMessage = document.getElementById('error-message');
    const closeErrorBtn = document.getElementById('close-error');
    
    // Result tags
    const resFilename = document.getElementById('res-filename');
    const resTokens = document.getElementById('res-tokens');
    
    // Metrics
    const metricOriginal = document.getElementById('metric-original');
    const metricProcessed = document.getElementById('metric-processed');
    const metricReduction = document.getElementById('metric-reduction');
    const metricChunks = document.getElementById('metric-chunks');
    const metricQuality = document.getElementById('metric-quality');
    const metricOcr = document.getElementById('metric-ocr');
    const readModal = document.getElementById('read-modal');
    const readModalFilename = document.getElementById('read-modal-filename');
    const readModalOutput = document.getElementById('read-modal-output');
    
    // Buttons
    const btnClear = document.getElementById('btn-clear');
    const btnCopy = document.getElementById('btn-copy');
    const btnDownload = document.getElementById('btn-download');
    const btnExit = document.getElementById('btn-exit');
    const btnReadMode = document.getElementById('btn-read-mode');
    const btnCloseReadMode = document.getElementById('btn-close-read-mode');
    const viewBtns = document.querySelectorAll('.view-btn');

    let currentResult = null;
    let lastUploadedFiles = [];
    let processingTimer = null;
    let processingTick = 0;

    const formatDescriptions = {
        json: 'Structured data for pipelines',
        markdown: 'Clean text for reading and prompts',
        html: 'Semantic markup for web tools'
    };

    // --- Drag and Drop Handlers ---
    uploadZone.addEventListener('click', () => fileInput.click());

    ['dragenter', 'dragover', 'dragleave', 'drop'].forEach(eventName => {
        uploadZone.addEventListener(eventName, preventDefaults, false);
    });

    function preventDefaults(e) {
        e.preventDefault();
        e.stopPropagation();
    }

    ['dragenter', 'dragover'].forEach(eventName => {
        uploadZone.addEventListener(eventName, () => uploadZone.classList.add('dropzone--drag'), false);
    });

    ['dragleave', 'drop'].forEach(eventName => {
        uploadZone.addEventListener(eventName, () => uploadZone.classList.remove('dropzone--drag'), false);
    });

    uploadZone.addEventListener('drop', handleDrop, false);
    fileInput.addEventListener('change', (e) => handleFiles(e.target.files));

    function handleDrop(e) {
        const dt = e.dataTransfer;
        const files = dt.files;
        handleFiles(files);
    }

    function handleFiles(files) {
        if (files.length === 0) return;

        const selectedFiles = Array.from(files);
        for (const file of selectedFiles) {
            if (file.size > 50 * 1024 * 1024) {
                showError(`${file.name} exceeds the 50MB limit.`);
                return;
            }

            if (!/\.(pdf|docx|pptx|csv)$/i.test(file.name)) {
                showError(`${file.name} is not a supported file type.`);
                return;
            }
        }

        lastUploadedFiles = selectedFiles;
        processFiles(selectedFiles);
    }

    // Handle format change after upload
    formatRadios.forEach(radio => {
        radio.addEventListener('change', () => {
            formatDescription.textContent = formatDescriptions[radio.value] || '';
            if (lastUploadedFiles.length > 0) {
                processFiles(lastUploadedFiles);
            }
        });
    });

    ocrModeRadios.forEach(radio => {
        radio.addEventListener('change', () => {
            if (lastUploadedFiles.length > 0) {
                processFiles(lastUploadedFiles);
            }
        });
    });

    ocrLanguageInput.addEventListener('change', () => {
        if (lastUploadedFiles.length > 0) {
            processFiles(lastUploadedFiles);
        }
    });

    function processFiles(files) {
        const format = document.querySelector('input[name="format"]:checked').value;
        const ocrMode = document.querySelector('input[name="ocrMode"]:checked').value;
        const ocrLanguage = ocrLanguageInput.value.trim() || 'eng';
        const formData = new FormData();
        files.forEach(file => formData.append('file', file));
        formData.append('format', format);
        formData.append('ocrMode', ocrMode);
        formData.append('ocrLanguage', ocrLanguage);

        // UI updates
        processingName.textContent = files.length > 1 ? `${files.length} files` : files[0].name;
        uploadSection.classList.add('hidden');
        resultsSection.classList.add('hidden');
        processingState.classList.remove('hidden');
        errorToast.classList.add('hidden');
        setStep('processing');
        startProcessingAnimation();

        fetch('/api/process', {
            method: 'POST',
            body: formData
        })
        .then(response => {
            if (!response.ok) {
                return response.json().then(err => { throw new Error(err.error || 'Server error'); });
            }
            return response.json();
        })
        .then(data => {
            stopProcessingAnimation();
            displayResults(data);
        })
        .catch(err => {
            stopProcessingAnimation();
            showError(err.message);
            processingState.classList.add('hidden');
            uploadSection.classList.remove('hidden');
            setStep('idle');
        })
        .finally(() => {
            // Reset input so same file can be selected again
            fileInput.value = '';
        });
    }

    function displayResults(data) {
        currentResult = data;
        processingState.classList.add('hidden');
        resultsSection.classList.remove('hidden');
        setStep('done');

        // Update tags
        resFilename.textContent = data.fileCount && data.fileCount > 1
            ? `${data.fileCount} files`
            : data.sourceFileName;
        if (data.originalTokenEstimate && data.originalTokenEstimate > data.tokenEstimate) {
            const saved = data.originalTokenEstimate - data.tokenEstimate;
            const percent = Math.round((saved / data.originalTokenEstimate) * 100);
            resTokens.innerHTML = `<span style="text-decoration: line-through; opacity: 0.5; margin-right: 4px;">${data.originalTokenEstimate.toLocaleString()}</span> ${data.tokenEstimate.toLocaleString()} tokens`;

            // Update metrics box
            metricOriginal.textContent = data.originalTokenEstimate.toLocaleString();
            metricProcessed.textContent = data.tokenEstimate.toLocaleString();
            metricReduction.textContent = `-${percent}%`;
        } else {
            resTokens.textContent = `~${data.tokenEstimate.toLocaleString()} tokens`;

            // Update metrics box
            metricOriginal.textContent = data.originalTokenEstimate ? data.originalTokenEstimate.toLocaleString() : '-';
            metricProcessed.textContent = data.tokenEstimate.toLocaleString();
            metricReduction.textContent = '0%';
        }

        metricChunks.textContent = data.chunkCount ? data.chunkCount.toLocaleString() : '-';
        metricQuality.textContent = typeof data.extractionQualityScore === 'number'
            ? `${data.extractionQualityScore}%`
            : '-';
        metricQuality.classList.toggle('k-metric-warn', data.extractionQualityScore < 60);
        if (data.ocrApplied) {
            metricOcr.textContent = 'Applied';
        } else if (data.ocrRecommended && data.ocrAvailable === false) {
            metricOcr.textContent = 'Unavailable';
        } else if (data.ocrRecommended) {
            metricOcr.textContent = 'Recommended';
        } else {
            metricOcr.textContent = 'Not needed';
        }
        metricOcr.classList.toggle('ocr-badge--applied', Boolean(data.ocrApplied));
        metricOcr.classList.toggle('ocr-badge--skip', !data.ocrApplied);

        // Update code block
        const languageClass = {
            json: 'language-json',
            markdown: 'language-markdown',
            html: 'language-html'
        }[data.format] || 'language-plaintext';
        outputCode.className = languageClass;
        outputCode.textContent = data.output;
        
        // Handle rendered previews
        if (data.format === 'markdown') {
            viewToggle.classList.remove('hidden');
            outputRendered.innerHTML = marked.parse(data.output);
            switchView('rendered');
        } else if (data.format === 'html') {
            viewToggle.classList.remove('hidden');
            outputRendered.innerHTML = data.output;
            switchView('rendered');
        } else {
            viewToggle.classList.add('hidden');
            switchView('raw');
        }

        // Highlight syntax
        hljs.highlightElement(outputCode);
    }

    function switchView(view) {
        viewBtns.forEach(btn => {
            if (btn.dataset.view === view) {
                btn.classList.add('active');
            } else {
                btn.classList.remove('active');
            }
        });

        if (view === 'rendered') {
            outputRendered.classList.remove('hidden');
            outputRaw.classList.add('hidden');
        } else {
            outputRendered.classList.add('hidden');
            outputRaw.classList.remove('hidden');
        }
    }

    viewBtns.forEach(btn => {
        btn.addEventListener('click', () => switchView(btn.dataset.view));
    });

    function showError(msg) {
        errorMessage.textContent = msg;
        errorToast.classList.remove('hidden');
        setTimeout(() => {
            errorToast.classList.add('hidden');
        }, 5000);
    }

    closeErrorBtn.addEventListener('click', () => {
        errorToast.classList.add('hidden');
    });

    // --- Actions ---
    btnClear.addEventListener('click', () => {
        currentResult = null;
        lastUploadedFiles = [];
        fileInput.value = '';
        
        resultsSection.classList.add('hidden');
        viewToggle.classList.add('hidden');
        uploadSection.classList.remove('hidden');
        setStep('idle');
        
        // Reset view state
        outputRaw.classList.remove('hidden');
        outputRendered.classList.add('hidden');
        viewBtns.forEach(btn => {
            if (btn.dataset.view === 'raw') btn.classList.add('active');
            else btn.classList.remove('active');
        });
        closeReadMode();
    });

    btnCopy.addEventListener('click', () => {
        if (!currentResult) return;
        navigator.clipboard.writeText(currentResult.output).then(() => {
            const originalText = btnCopy.innerHTML;
            btnCopy.classList.add('btn-secondary--done');
            btnCopy.innerHTML = 'Copied';
            setTimeout(() => {
                btnCopy.innerHTML = originalText;
                btnCopy.classList.remove('btn-secondary--done');
            }, 2000);
        });
    });

    btnDownload.addEventListener('click', () => {
        if (!currentResult) return;
        
        const ext = {
            json: '.json',
            markdown: '.md',
            html: '.html'
        }[currentResult.format] || '.txt';
        const baseName = currentResult.fileCount && currentResult.fileCount > 1
            ? "kantara_batch"
            : currentResult.sourceFileName.replace(/\.[^/.]+$/, "");
        const filename = baseName + "_processed" + ext;
        
        const mimeType = currentResult.format === 'html'
            ? 'text/html;charset=utf-8'
            : 'text/plain;charset=utf-8';
        const blob = new Blob([currentResult.output], { type: mimeType });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        URL.revokeObjectURL(url);
    });

    btnReadMode.addEventListener('click', () => {
        if (!currentResult) return;
        readModalFilename.textContent = outputFileName(currentResult);
        readModalOutput.textContent = currentResult.output;
        readModal.classList.remove('hidden');
    });

    btnCloseReadMode.addEventListener('click', closeReadMode);

    readModal.addEventListener('click', (event) => {
        if (event.target === readModal) {
            closeReadMode();
        }
    });

    document.addEventListener('keydown', (event) => {
        if (event.key === 'Escape') {
            closeReadMode();
        }
    });

    btnExit.addEventListener('click', () => {
        fetch('/api/shutdown', { method: 'POST' })
            .finally(() => {
                document.body.innerHTML = `
                    <div class="shutdown-state">
                        <h1>Kantara stopped</h1>
                        <p>You can close this browser tab.</p>
                    </div>
                `;
            });
    });

    function setStep(phase) {
        const steps = [stepUpload, stepReview, stepDownload].filter(Boolean);
        steps.forEach(step => {
            step.classList.remove('step-item--active');
            const dot = step.querySelector('.step-dot');
            if (dot) {
                dot.classList.remove('step-dot--active');
            }
        });

        const active = phase === 'done' ? stepDownload : phase === 'processing' ? stepReview : stepUpload;
        if (!active) {
            return;
        }
        active.classList.add('step-item--active');
        const dot = active.querySelector('.step-dot');
        if (dot) {
            dot.classList.add('step-dot--active');
        }
    }

    function startProcessingAnimation() {
        stopProcessingAnimation();
        processingTick = 0;
        updateProcessingAnimation();
        processingTimer = setInterval(() => {
            processingTick = (processingTick + 1) % 3;
            updateProcessingAnimation();
        }, 700);
    }

    function stopProcessingAnimation() {
        if (processingTimer) {
            clearInterval(processingTimer);
            processingTimer = null;
        }
    }

    function updateProcessingAnimation() {
        const steps = processingState.querySelectorAll('.proc-step');
        steps.forEach((step, index) => {
            const dot = step.querySelector('.p-dot');
            step.classList.toggle('proc-step--active', index === processingTick);
            if (dot) {
                dot.classList.toggle('p-dot--active', index === processingTick);
                dot.classList.toggle('p-dot--done', index < processingTick);
            }
        });
    }

    function closeReadMode() {
        readModal.classList.add('hidden');
    }

    function outputFileName(result) {
        const ext = {
            json: '.json',
            markdown: '.md',
            html: '.html'
        }[result.format] || '.txt';
        const baseName = result.fileCount && result.fileCount > 1
            ? "kantara_batch"
            : result.sourceFileName.replace(/\.[^/.]+$/, "");
        return baseName + "_processed" + ext;
    }
});
