// The server supplies the slider ranges and calculates the preview with the desktop calibration code.
import {notifyComboChange} from './set-config-api.js';
import {state} from './set-config-state.js';
import {escapeHtml, showToast} from './set-config-ui.js';

const edits = new Map();
const pending = new Map();
let previewTimer = null;
let previewRequest = Promise.resolve();
let previewVersion = 0;

function panel() {
    return document.getElementById('colorCorrectionControls');
}

function sliderHtml(slider, rowLabel) {
    const id = 'cc-' + slider.id.replace('.', '-');
    const range = slider.range;
    const label = rowLabel ? rowLabel + ' · ' + slider.label : slider.label;
    return '<div class="cc-slider"><label for="' + id + '" class="' + (rowLabel ? 'cc-axis-label' : 'cc-gain-label')
        + '"><span aria-hidden="true">' + escapeHtml(slider.label) + '</span><span class="visually-hidden">'
        + escapeHtml(label) + '</span></label><div class="cc-slider-track"><input type="range" class="form-range cc-range"'
        + ' id="' + id + '" style="--cc-hue:' + Number(slider.hue) + 'deg"'
        + ' data-axis="' + escapeHtml(slider.axis || 'GAIN') + '" aria-label="' + escapeHtml(label)
        + '" data-calibration="' + slider.id + '" data-suffix="'
        + escapeHtml(slider.suffix || '') + '" data-neutral="' + range.neutral + '" min="' + range.min + '" max="' + range.max
        + '" step="' + range.step + '" value="' + range.neutral + '"><output for="' + id + '"></output></div></div>';
}

export function buildColorCorrectionHtml() {
    const options = state.colorCorrection;
    if (!options) return '';

    const columns = Object.values(options.axes).map(label => '<span>' + escapeHtml(label) + '</span>').join('');
    const rows = options.rows.map(function (row) {
        const sliders = row.sliders.map(slider => sliderHtml({...slider, hue: row.hue}, row.label)).join('');
        return '<div class="cc-row"><strong class="cc-row-label">' + escapeHtml(row.label) + '</strong>' + sliders + '</div>';
    }).join('');
    const gains = options.whiteBalanceEditable
        ? '<fieldset class="cc-white-balance"><legend>' + escapeHtml(options.whiteBalanceLabel)
        + '</legend><div class="cc-gains">' + options.gains.map(function (slider) {
            return sliderHtml({...slider, suffix: '%'});
        }).join('') + '</div><div class="form-check mt-2" title="' + escapeHtml(options.highlightsOnlyHelp) + '">'
        + '<input class="form-check-input" type="checkbox" id="ccHighlightsOnly" data-calibration="highlightsOnly">'
        + '<label class="form-check-label" for="ccHighlightsOnly">' + escapeHtml(options.highlightsOnlyLabel)
        + '</label></div></fieldset>'
        : '';
    const hue = options.sampleHueRange;
    const samples = ['ccBefore', 'ccAfter'].map(id =>
        '<div class="cc-sample"><span class="cc-swatch" id="' + id + '" aria-hidden="true"></span>'
        + '<span class="cc-sample-caption" id="' + id + 'Text"><span class="cc-sample-label"></span> '
        + '<span class="cc-sample-values"></span></span></div>').join('');

    return '<fieldset id="colorCorrectionControls" disabled>'
        + '<div class="cc-row cc-header" aria-hidden="true"><span></span>' + columns + '</div>' + rows + gains
        + '<fieldset class="cc-preview"><legend>' + escapeHtml(options.sampleLabel) + '</legend>'
        + '<label for="ccSampleHue">' + escapeHtml(options.axes.HUE) + '</label><div class="cc-slider-track">'
        + '<input class="form-range cc-range" id="ccSampleHue" type="range" data-suffix="°" min="' + hue.min
        + '" max="' + hue.max + '" step="' + hue.step + '" value="' + hue.neutral + '"><output for="ccSampleHue"></output></div>'
        + '<div class="cc-samples">' + samples + '</div></fieldset>'
        + '<button type="button" class="btn btn-outline-secondary" id="ccReset">' + escapeHtml(options.resetLabel) + '</button></fieldset>';
}

function readout(control) {
    control.nextElementSibling.textContent = control.value + (control.dataset.suffix || '');
}

function renderSample(id, label, channels, displayed) {
    document.getElementById(id).style.backgroundColor = 'rgb(' + displayed.join(',') + ')';
    const caption = document.getElementById(id + 'Text');
    const [title, values] = label.split(/ (?=\(\{0\})/, 2);
    caption.firstElementChild.textContent = title;
    caption.lastElementChild.textContent = (values ?? '(' + channels.join(', ') + ')').replace(/\{(\d+)\}/g, function (_, index) {
        return String(channels[Number(index)]);
    });
}

function requestPreview() {
    previewTimer = null;
    const hue = Number(document.getElementById('ccSampleHue').value);
    const version = ++previewVersion;
    previewRequest = previewRequest.then(async function () {
        const changes = Object.fromEntries(pending);
        pending.clear();
        try {
            const response = await notifyComboChange('colorCorrection', {edits: changes, hue: hue});
            const preview = await response.json();
            if (version === previewVersion) {
                const options = state.colorCorrection;
                renderSample('ccBefore', options.beforeLabel, preview.before, preview.before);
                renderSample('ccAfter', preview.rgbw ? options.afterRgbwLabel : options.afterLabel, preview.after, preview.display);
            }
        } catch (error) {
            Object.entries(changes).forEach(function ([id, value]) {
                if (!pending.has(id) && edits.get(id) === value) pending.set(id, value);
            });
            showToast(escapeHtml(error.message), 'bg-danger text-white');
        }
    });
    return previewRequest;
}

export function refreshColorCorrectionPreview() {
    if (!panel() || !state.lastConfig) return;
    readout(document.getElementById('ccSampleHue'));
    previewVersion++;
    clearTimeout(previewTimer);
    previewTimer = setTimeout(requestPreview, 80);
}

function setCalibrationValue(control, value) {
    if (control.type === 'checkbox') {
        control.checked = value ?? false;
    } else {
        control.value = value ?? control.dataset.neutral;
        readout(control);
    }
}

function editControl(control) {
    const key = control.dataset.calibration;
    const value = control.type === 'checkbox' ? control.checked : Number(control.value);
    edits.set(key, value);
    pending.set(key, value);
}

export function wireColorCorrection() {
    if (!panel()) return;
    panel().addEventListener('input', function (event) {
        const control = event.target;
        if (control.dataset.calibration) {
            if (control.type === 'range') readout(control);
            editControl(control);
        }
        refreshColorCorrectionPreview();
    });
    document.getElementById('ccReset').addEventListener('click', function () {
        panel().querySelectorAll('[data-calibration]').forEach(function (control) {
            setCalibrationValue(control);
            editControl(control);
        });
        refreshColorCorrectionPreview();
    });
}

export function fillColorCorrection(config) {
    if (!panel()) return;
    panel().querySelectorAll('[data-calibration]').forEach(function (control) {
        setCalibrationValue(control, config?.[control.dataset.calibration]);
    });
    panel().disabled = false;
    refreshColorCorrectionPreview();
}

export function flushColorCorrection() {
    if (previewTimer === null && pending.size === 0) return previewRequest;
    clearTimeout(previewTimer);
    return requestPreview();
}

export function colorCorrectionEdits() {
    return edits.size ? Object.fromEntries(edits) : undefined;
}

export function markColorCorrectionSaved() {
    edits.clear();
    pending.clear();
}

export function setColorCorrectionSaving(saving) {
    if (!panel()) return;
    panel().disabled = saving;
}
