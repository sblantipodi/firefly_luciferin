// Entry point of the LUCIFERIN web configuration page: wires together the form, device picker, profiles, live preview and status polling
// modules, and handles loading/saving the configuration against the ConfigServer HTTP endpoints.
import {state} from './set-config-state.js';
import {fetchJson, notifyComboChange, postResponse, removeCubeLut, uploadCubeLut} from './set-config-api.js';
import {buildForm, collectPayload, fillForm} from './set-config-core.js';
import {
    flushColorCorrection,
    markColorCorrectionSaved,
    refreshColorCorrectionPreview,
    setColorCorrectionSaving,
    wireColorCorrection
} from './set-config-color-correction.js';
import {
    applyAutoOutputDevice,
    initColorPicker,
    initializeSatellites,
    refreshDevices,
    refreshLdrLabel,
    refreshSerialPortSuggestions,
    syncDeviceFromPrefs,
    wireSatellites,
    wireSettingsLogo
} from './set-config-device.js';
import {addProfile, renderProfiles} from './set-config-profiles.js';
import {wireLivePreviewButton, withLivePreviewRestart} from './set-config-preview.js';
import {pollServerStatus} from './set-config-status.js';
import {escapeHtml, showToast, updateEditableComboOptions} from './set-config-ui.js';

// Saves the form, asking for confirmation only when the server requires a restart.
async function saveForm() {
    var button = document.getElementById('saveSettings');
    var temperature = document.getElementById('whiteTemperature');
    var payload;
    try {
        payload = collectPayload();
        if (payload.baudRate === String(state.lastConfig?.baudRate)) {
            delete payload.baudRate;
        }
    } catch (e) {
        showToast((state.fieldLabels['web.collectError'] || 'Invalid value:') + ' ' + e.message, 'bg-danger text-white');
        console.error('collectPayload failed', e);
        return false;
    }
    var options = {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify(payload)
    };
    button.disabled = true;
    temperature.disabled = true;
    setColorCorrectionSaving(true);
    try {
        await flushColorCorrection();
        var response = await fetch('setConfig?allowRestart=false', options);
        if (response.status === 409) {
            if (!confirm(state.fieldLabels['web.restartConfirm'] || 'Luciferin needs to restart to apply these settings. Proceed?')) {
                return false;
            }
            response = await fetch('setConfig', options);
        }
        if (!response.ok) {
            throw new Error(await response.text() || response.statusText);
        }
        var result = await response.json();
        if (result.config) {
            state.lastConfig = result.config;
            markColorCorrectionSaved();
            syncMqttDiscoveryButtons();
        }
        showToast(state.fieldLabels['web.settingsSaved'] || 'Settings saved', 'bg-success text-white');
        return true;
    } catch (err) {
        showToast('Error: ' + err.message, 'bg-danger text-white');
        console.error('saveForm failed', err);
        return false;
    } finally {
        button.disabled = false;
        temperature.disabled = false;
        setColorCorrectionSaving(false);
    }
}

// Enables the single-device checkbox when the detected displays offer multiple monitor choices.
function syncSingleDeviceAvailability() {
    document.getElementById('multiScreenSingleDevice').disabled =
        ((state.fieldOptions.multiMonitor || {}).options || []).length < 2;
}

// Sends the add or remove action for MQTT discovery entities and reports the result.
function runMqttDiscovery(action) {
    var button = document.getElementById(action === 'add' ? 'addButton' : 'removeButton');
    button.disabled = true;
    fetch('mqttDiscovery', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({action: action})
    }).then(function (response) {
        return response.text().then(function (body) {
            if (!response.ok) {
                throw new Error(body || response.statusText);
            }
            showToast(state.fieldLabels[action === 'add' ? 'mqttDiscoveryAdd' : 'mqttDiscoveryRemove'], 'bg-success text-white');
        });
    }).catch(function (error) {
        showToast('Error: ' + error.message, 'bg-danger text-white');
    }).finally(function () {
        button.disabled = false;
    });
}

// Enables MQTT discovery actions only while the saved broker connection is active.
function syncMqttDiscoveryButtons() {
    var enabled = document.getElementById('mqttEnable').checked && !!state.lastConfig.mqttEnable;
    document.getElementById('addButton').disabled = !enabled;
    document.getElementById('removeButton').disabled = !enabled;
}

// Offers Ethernet-only provisioning for prebuilt boards and custom SPI adapters.
function syncImprovEthernetFields() {
    var mode = document.getElementById('improvEthernetMode').value;
    var ethernet = mode === 'ETH_PREBUILT' || mode === 'ETH_CUSTOM_SPI';
    var disableWifi = document.getElementById('improvDisableWifi');
    document.getElementById('field-improvDisableWifi').hidden = !ethernet;
    if (!ethernet) {
        disableWifi.checked = false;
    }
    ['improvSsid', 'improvSsidToggle', 'improvWifiPwd'].forEach(function (id) {
        document.getElementById(id).disabled = disableWifi.checked;
    });
    document.getElementById('field-improvEthernetBoard').hidden = mode !== 'ETH_PREBUILT';
    ['improvMi', 'improvMo', 'improvSck', 'improvCs'].forEach(function (id) {
        document.getElementById('field-' + id).hidden = mode !== 'ETH_CUSTOM_SPI';
    });
}

// Replaces an editable combo box's suggestions while preserving a manually entered value.
function updateImprovSuggestions(id, values) {
    var input = document.getElementById(id);
    updateEditableComboOptions(id, (values || []).map(function (value) {
        return {value: value, label: value};
    }));
    if (!input.value && values && values.length && id === 'improvComPort') {
        input.value = values[0];
    }
}

// Refreshes Wi-Fi and serial port suggestions when the provisioning accordion opens.
function refreshProvisioningOptions() {
    fetchJson('provisioningOptions').then(function (options) {
        updateImprovSuggestions('improvSsid', options.ssids);
        updateImprovSuggestions('improvComPort', options.ports);
    }).catch(function (error) {
        showToast('Error: ' + error.message, 'bg-danger text-white');
    });
}

// Sends only provisioning values to the serial endpoint; these fields are not saved as configuration.
function runProvisioning() {
    var button = document.getElementById('improvProvisionButton');
    var value = function (id) {
        return document.getElementById(id).value;
    };
    var wifiDisabled = document.getElementById('improvDisableWifi').checked;
    var request = {
        wifiDisabled: wifiDisabled,
        ssid: wifiDisabled ? '' : value('improvSsid'), wifiPassword: wifiDisabled ? '' : value('improvWifiPwd'),
        deviceName: value('improvDeviceName'), comPort: value('improvComPort'),
        baudRate: value('improvBaudrate'), ethernetMode: value('improvEthernetMode'),
        ethernetBoard: value('improvEthernetBoard'), mi: value('improvMi'),
        mo: value('improvMo'), sck: value('improvSck'), cs: value('improvCs'),
        mqttEnabled: document.getElementById('mqttEnable').checked,
        mqttHost: value('mqttHost'), mqttPort: value('mqttPort'),
        mqttUser: value('mqttUser'), mqttPassword: value('mqttPwd')
    };
    button.disabled = true;
    fetch('provisionDevice', {
        method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(request)
    }).then(function (response) {
        return response.text().then(function (body) {
            if (!response.ok) {
                throw new Error(body || response.statusText);
            }
            showToast(state.fieldLabels.improvAction, 'bg-success text-white');
        });
    }).catch(function (error) {
        showToast('Error: ' + error.message, 'bg-danger text-white');
    }).finally(function () {
        button.disabled = false;
    });
}

// Installs the provisioning controls and their default values from the JavaFX dialog.
function wireProvisioning() {
    document.getElementById('improvEthernetMode').value = 'ETH_NO_ETH';
    document.getElementById('improvBaudrate').value = '115200';
    document.getElementById('improvEthernetBoard').selectedIndex = 0;
    updateImprovSuggestions('improvComPort', (state.fieldOptions.improvComPort || {}).options?.map(function (option) {
        return option.value;
    }) || []);
    document.getElementById('improvEthernetMode').addEventListener('change', syncImprovEthernetFields);
    document.getElementById('improvDisableWifi').addEventListener('change', syncImprovEthernetFields);
    document.getElementById('improvProvisionButton').addEventListener('click', runProvisioning);
    document.getElementById('sub-network-provisioning').addEventListener('shown.bs.collapse', refreshProvisioningOptions);
    syncImprovEthernetFields();
}

// Shows the audio or color controls used by the selected effect in the Misc tab.
function syncMiscEffectFields() {
    var effect = document.getElementById('effect').value;
    var audioValues = ((state.fieldOptions.miscAudioEffects || {}).options || []).map(function (option) {
        return option.value;
    });
    var audio = audioValues.includes(effect);
    ['audioDevice', 'audioChannels', 'audioLoopbackGain'].forEach(function (id) {
        document.getElementById('field-' + id).hidden = !audio;
    });
    ['colorMode', 'gamma'].forEach(function (id) {
        document.getElementById('field-' + id).hidden = audio;
    });
}

// Enables the adaptive gamma level only when the dialog's checkbox is selected.
function syncGammaControls() {
    document.getElementById('gammaLevel').disabled = !document.getElementById('enableAutomaticGamma').checked;
}

// Shows the advanced smoothing fields only for the custom level.
function syncSmoothingAdvancedVisibility() {
    var selected = document.getElementById('smoothingType').value;
    var custom = Object.keys(state.smoothingPresets).length > 0 && !state.smoothingPresets[selected];
    ['emaAlpha', 'smoothingCaptureFramerate', 'frameInsertionTarget', 'smoothingTargetFramerate']
        .forEach(function (id) {
            document.getElementById('field-' + id).hidden = !custom;
        });
}

// Updates the read-only capture rate, target control, and advanced field visibility.
function refreshSmoothingPreview() {
    var frames = Number(document.getElementById('frameInsertionTarget').value);
    var target = Number(document.getElementById('smoothingTargetFramerate').value);
    var rate = frames === 0 ? document.getElementById('desiredFramerate').value.replace(/ FPS$/, '')
        : String(target === 120 ? frames * 2 : target === 30 ? Math.floor(frames / 2) : frames);
    document.getElementById('smoothingCaptureFramerate').value = /^\d+$/.test(rate) ? rate + ' FPS' : rate;
    document.getElementById('smoothingTargetFramerate').disabled = frames === 0;
    syncSmoothingAdvancedVisibility();
}

// Applies a named preset locally or recognizes a custom combination of dialog controls.
function syncSmoothingControls(changedId) {
    var type = document.getElementById('smoothingType');
    if (changedId === 'smoothingType') {
        var preset = state.smoothingPresets[type.value];
        if (preset) {
            ['emaAlpha', 'frameInsertionTarget', 'smoothingTargetFramerate'].forEach(function (id) {
                document.getElementById(id).value = String(preset[id]);
            });
        }
    } else if (changedId !== 'desiredFramerate') {
        var match = Object.entries(state.smoothingPresets).find(function (entry) {
            return ['emaAlpha', 'frameInsertionTarget', 'smoothingTargetFramerate'].every(function (id) {
                return Number(document.getElementById(id).value) === Number(entry[1][id]);
            });
        });
        var custom = Array.from(type.options).find(function (option) {
            return !state.smoothingPresets[option.value];
        });
        type.value = match ? match[0] : (custom ? custom.value : type.value);
    }
    refreshSmoothingPreview();
}

// Wires all smoothing controls, including the capture rate readout.
function wireSmoothingControls() {
    ['smoothingType', 'emaAlpha', 'frameInsertionTarget', 'smoothingTargetFramerate',
        'desiredFramerate'].forEach(function (id) {
        document.getElementById(id).addEventListener('change', function () {
            syncSmoothingControls(id);
        });
    });
}

// Enables LDR controls only when readings are active and respects the continuous-reading interval.
function syncLdrControls() {
    var enabled = document.getElementById('enableLDR').checked;
    var interval = Number(document.getElementById('ldrInterval').value);
    ['ldrInterval', 'minimumBrightness', 'calibrateLDR', 'resetLDR'].forEach(function (id) {
        document.getElementById(id).disabled = !enabled;
    });
    document.getElementById('ldrTurnOff').disabled = !enabled || interval === 0;
    document.getElementById('ldrLabel').classList.toggle('text-muted', !enabled);
}

// Confirms and sends the current LDR controls for calibration or reset.
function runLdrAction(action) {
    if (!confirm(state.fieldLabels.ldrConfirm)) {
        return;
    }
    var button = document.getElementById(action === 2 ? 'calibrateLDR' : 'resetLDR');
    button.disabled = true;
    var payload = {
        action: action,
        enableLDR: document.getElementById('enableLDR').checked,
        ldrTurnOff: document.getElementById('ldrTurnOff').checked,
        ldrInterval: Number(document.getElementById('ldrInterval').value),
        ldrMin: Number(document.getElementById('minimumBrightness').value)
    };
    fetch('ldrAction', {
        method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)
    }).then(function (response) {
        return response.text().then(function (body) {
            if (!response.ok) throw new Error(body || response.statusText);
            showToast(action === 2 ? state.fieldLabels.ldrCalibrated : state.fieldLabels.ldrReset,
                'bg-success text-white');
        });
    }).catch(function (error) {
        showToast(state.fieldLabels.ldrError + ': ' + error.message, 'bg-danger text-white');
    }).finally(syncLdrControls);
}

// Connects the eye-care accordion's LDR controls and action buttons.
function wireLdrControls() {
    document.getElementById('enableLDR').addEventListener('change', syncLdrControls);
    document.getElementById('ldrInterval').addEventListener('change', syncLdrControls);
    document.getElementById('calibrateLDR').addEventListener('click', function () {
        runLdrAction(2);
    });
    document.getElementById('resetLDR').addEventListener('click', function () {
        runLdrAction(3);
    });
}

// Applies server-provided translations to fixed controls outside the generated form.
function localizeSettingsPage() {
    var fields = [
        ['saveSettings', 'saveSettings', 'textContent'],
        ['showLivePreview', 'showPreview', 'textContent'],
        ['newProfileName', 'newProfileName', 'placeholder'],
        ['addProfile', 'addProfile', 'textContent'],
        ['appLog', 'openLog', 'textContent'],
        ['pauseLogScroll', 'pauseLogScroll', 'textContent'],
        ['copyLog', 'copyLog', 'textContent'],
        ['runtimeLogLevelLabel', 'logLevel', 'textContent']
    ];
    fields.forEach(function (entry) {
        var label = state.fieldLabels['web.' + entry[1]];
        if (label) {
            document.getElementById(entry[0])[entry[2]] = label;
        }
    });
    var profileHelp = document.querySelector('#miscProfilesHost .form-text');
    if (profileHelp && state.fieldLabels['web.profileHelp']) {
        profileHelp.textContent = state.fieldLabels['web.profileHelp'];
    }
}

// Applies live Misc controls and reports any server-side validation or device error.
function sendLiveChange(name, value) {
    return notifyComboChange(name, value).catch(function (error) {
        showToast('Error: ' + error.message, 'bg-danger text-white');
        throw error;
    });
}

// Refresh only the LUT choices after import or removal, preserving other unsaved form values.
function wireLutUpload() {
    var button = document.getElementById('uploadCubeLut');
    var remove = document.getElementById('removeCubeLut');
    var select = document.getElementById('cubeLut');
    var input = document.getElementById('cubeLutFile');
    function syncButtons() {
        remove.hidden = !((state.fieldOptions.userCubeLuts || {}).options || []).some(function (option) {
            return option.value === select.value;
        });
    }
    function updateChoices(result) {
        state.fieldOptions.cubeLut = {
            type: 'string', options: result.luts.map(function (name) {
                return {value: name, label: name};
            })
        };
        state.fieldOptions.userCubeLuts = {
            type: 'string', options: result.userLuts.map(function (name) {
                return {value: name, label: name};
            })
        };
        select.replaceChildren();
        result.luts.forEach(function (name) {
            select.add(new Option(name, name));
        });
        select.value = result.filename;
        select.dispatchEvent(new Event('change', {bubbles: true}));
    }
    function setBusy(busy) {
        button.disabled = busy;
        remove.disabled = busy;
        select.disabled = busy;
    }
    select.addEventListener('change', syncButtons);
    syncButtons();
    button.addEventListener('click', function () {
        input.click();
    });
    input.addEventListener('change', function () {
        var file = input.files[0];
        if (!file) return;
        setBusy(true);
        uploadCubeLut(file).then(updateChoices).catch(function (error) {
            showToast(escapeHtml('Error: ' + error.message), 'bg-danger text-white');
        }).finally(function () {
            setBusy(false);
            input.value = '';
        });
    });
    remove.addEventListener('click', function () {
        setBusy(true);
        removeCubeLut(select.value).then(updateChoices).catch(function (error) {
            showToast(escapeHtml('Error: ' + error.message), 'bg-danger text-white');
        }).finally(function () {
            setBusy(false);
        });
    });
}

// Keeps the LED button text and pressed state aligned with the running state.
function setMiscLedButton(on) {
    var button = document.getElementById('toggleLed');
    button.setAttribute('aria-pressed', String(on));
    button.textContent = on ? state.fieldLabels.turnLedOff : state.fieldLabels.turnLedOn;
    button.classList.toggle('btn-primary', on);
    button.classList.toggle('btn-outline-primary', !on);
}

// Wires selects and editable Misc controls to their live server actions.
function wireSelectChangeListeners() {
    document.querySelectorAll('select').forEach(function (el) {
        el.addEventListener('change', function () {
            if (el.id === 'runtimeLogLevel' && el.value === 'TRACE') {
                window.alert(state.fieldLabels['web.traceWarning'] || 'Most detailed diagnostics. Debug only, resource-intensive.');
            }
            if (!el.id.startsWith('improv') && !['luminosityThreshold', 'brightnessLimiter',
                'ldrInterval', 'minimumBrightness'].includes(el.id)) {
                var value = el.value;
                var change = function () {
                    return sendLiveChange(el.id, value);
                };
                var request = el.id === 'resamplingFactor' ? withLivePreviewRestart(change) : change();
                request.then(function () {
                    if (el.id === 'effect') setMiscLedButton(true);
                    if (el.id === 'colorMode' || (['gamma', 'gammaLevel'].includes(el.id) && document.getElementById('ccHighlightsOnly')?.checked)) {
                        refreshColorCorrectionPreview();
                    }
                }).catch(function (error) {
                    if (el.id === 'resamplingFactor') {
                        showToast('Unable to update live preview: ' + error.message, 'bg-danger text-white');
                    }
                });
            }
        });
    });
    ['brightness', 'whiteTemperature', 'audioLoopbackGain', 'desiredFramerate'].forEach(function (id) {
        document.getElementById(id).addEventListener('change', function (event) {
            sendLiveChange(id, event.target.value).then(function () {
                if (id === 'brightness' || id === 'whiteTemperature') {
                    refreshColorCorrectionPreview();
                }
            }).catch(function () {
            });
        });
    });
    var toggleLed = document.getElementById('toggleLed');
    toggleLed.addEventListener('click', function () {
        var on = toggleLed.getAttribute('aria-pressed') !== 'true';
        toggleLed.disabled = true;
        sendLiveChange('toggleLed', on).then(function () {
            setMiscLedButton(on);
        }).catch(function () {
        }).finally(function () {
            toggleLed.disabled = false;
        });
    });
}

function revealSettingsPage() {
    document.getElementById('settingsContainer').classList.add('page-ready');
}

/** Connects the Devices update button to the manual update endpoint and reports the result of the request. */
function wireUpdateButton() {
    var button = document.getElementById('checkForUpdatesButton');
    button.addEventListener('click', async function () {
        button.disabled = true;
        try {
            await postResponse('checkForUpdates', '{}');
            showToast(state.fieldLabels['web.updateRequested'], 'bg-success text-white');
        } catch (error) {
            showToast(state.fieldLabels['web.updateRequestError'], 'bg-danger text-white');
        } finally {
            button.disabled = false;
        }
    });
}

// Copies log text even on LAN HTTP pages where the Clipboard API is unavailable.
async function copyLogToClipboard(contents) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
        try {
            await navigator.clipboard.writeText(contents);
            return;
        } catch (error) {
            // Try the browser's legacy copy action when clipboard permissions are denied.
        }
    }
    var focused = document.activeElement;
    var textarea = document.createElement('textarea');
    textarea.value = contents;
    textarea.readOnly = true;
    textarea.style.position = 'fixed';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    try {
        textarea.focus({preventScroll: true});
        textarea.select();
        if (!document.execCommand('copy')) {
            throw new Error('Copy failed');
        }
    } finally {
        textarea.remove();
        if (focused) focused.focus({preventScroll: true});
    }
}

// Color each entry by its level, including continuation lines, while keeping log messages as plain text.
function renderLog(output, contents) {
    var fragment = document.createDocumentFragment();
    var level;
    contents.split(/(?<=\n)/).forEach(function (line) {
        var header = line.match(/^(?:\[Instance #\d+\]\s+)?\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}[,.]\d+\s+(TRACE|DEBUG|INFO|WARN|ERROR)\b/);
        if (header) level = header[1];
        var span = document.createElement('span');
        if (['DEBUG', 'WARN', 'ERROR'].includes(level)) {
            span.className = 'app-log-' + level.toLowerCase();
        }
        span.textContent = line;
        fragment.appendChild(span);
    });
    output.replaceChildren(fragment);
}

// Freeze the displayed snapshot while paused so the rolling 1000-line tail cannot shift old entries.
function wireLogAccordion() {
    var panel = document.getElementById('section-info');
    var output = document.getElementById('appLog');
    var pauseButton = document.getElementById('pauseLogScroll');
    var copyButton = document.getElementById('copyLog');
    var timer;
    var loading = false;
    var paused = false;

    function refreshLog() {
        if (loading || paused) {
            return;
        }
        loading = true;
        fetch('log', {cache: 'no-store'}).then(function (response) {
            if (response.status === 404) {
                return 'Log file not found.';
            }
            if (!response.ok) {
                throw new Error(response.statusText);
            }
            return response.text();
        }).then(function (contents) {
            if (panel.classList.contains('show') && !paused) {
                renderLog(output, contents || 'Log file is empty.');
                output.scrollTop = output.scrollHeight;
            }
        }).catch(function (error) {
            if (panel.classList.contains('show') && !paused) {
                output.textContent = 'Unable to load log: ' + error.message;
            }
        }).finally(function () {
            loading = false;
        });
    }

    pauseButton.addEventListener('click', function () {
        paused = !paused;
        pauseButton.setAttribute('aria-pressed', String(paused));
        pauseButton.textContent = paused
            ? (state.fieldLabels['web.resumeLogScroll'] || 'Resume auto-scroll')
            : (state.fieldLabels['web.pauseLogScroll'] || 'Pause auto-scroll');
        if (!paused) {
            output.scrollTop = output.scrollHeight;
            refreshLog();
        }
    });
    copyButton.addEventListener('click', async function () {
        copyButton.disabled = true;
        try {
            var response = await fetch('log?full=true', {cache: 'no-store'});
            if (!response.ok) {
                throw new Error(response.statusText);
            }
            await copyLogToClipboard(await response.text());
            showToast(state.fieldLabels['web.logCopied'] || 'Log copied to clipboard.', 'bg-success text-white');
        } catch (error) {
            showToast(state.fieldLabels['web.logCopyError'] || 'Unable to copy log to clipboard.', 'bg-danger text-white');
        } finally {
            copyButton.disabled = false;
        }
    });

    panel.addEventListener('shown.bs.collapse', function () {
        refreshLog();
        timer = setInterval(refreshLog, 3000);
    });
    panel.addEventListener('hidden.bs.collapse', function () {
        clearInterval(timer);
    });
}

// Refresh just the audio selector when native discovery finishes, preserving the user's selection.
function refreshAudioDevicesWhenReady(attempt) {
    if (attempt >= 30) {
        return;
    }
    setTimeout(function () {
        fetchJson('getFieldOptions', {cache: 'no-store'}).then(function (data) {
            if (data.audioDevicesPending) {
                refreshAudioDevicesWhenReady(attempt + 1);
                return;
            }
            var field = data.options && data.options.audioDevice;
            var select = document.getElementById('audioDevice');
            if (!field || !select) {
                return;
            }
            state.fieldOptions.audioDevice = field;
            var selected = select.value;
            select.replaceChildren();
            field.options.forEach(function (entry) {
                select.add(new Option(entry.label, entry.value));
            });
            if (selected && !Array.prototype.some.call(select.options, function (option) {
                return option.value === selected;
            })) {
                select.add(new Option(selected, selected));
            }
            select.value = selected;
        }).catch(function () {
            refreshAudioDevicesWhenReady(attempt + 1);
        });
    }, 1000);
}

$(function () {
    var audioDevicesPending = false;
    fetchJson('sectionTitles').then(function (titles) {
        state.sectionTitles = titles || {};
    }).catch(function () {
    }).then(function () {
        return fetchJson('getFieldOptions', {cache: 'no-store'});
    }).then(function (data) {
        state.fieldOptions = (data && data.options) || {};
        audioDevicesPending = !!(data && data.audioDevicesPending);
        state.smoothingPresets = (data && data.smoothingPresets) || {};
        state.bottomRowLayouts = (data && data.bottomRowLayouts) || {};
        state.colorCorrection = data && data.colorCorrection;
        state.fieldLabels = (data && data.labels) || {};
        buildForm();
        document.getElementById('webMcpServerEnabled').disabled = !!(data && data.headlessMode);
        localizeSettingsPage();
        wireUpdateButton();
        wireLogAccordion();
        document.getElementById('saveSettings').addEventListener('click', saveForm);
        document.getElementById('wirelessStream').addEventListener('change', refreshSerialPortSuggestions);
        document.getElementById('multiMonitor').addEventListener('change', function () {
            refreshSerialPortSuggestions();
            syncSingleDeviceAvailability();
        });
        document.getElementById('addButton').addEventListener('click', function () {
            runMqttDiscovery('add');
        });
        document.getElementById('removeButton').addEventListener('click', function () {
            runMqttDiscovery('remove');
        });
        document.getElementById('mqttEnable').addEventListener('change', syncMqttDiscoveryButtons);
        syncMqttDiscoveryButtons();
        wireProvisioning();
        wireSatellites();
        document.getElementById('effect').addEventListener('change', syncMiscEffectFields);
        document.getElementById('enableAutomaticGamma').addEventListener('change', function (event) {
            syncGammaControls();
            sendLiveChange('enableAutomaticGamma', event.target.checked).then(function () {
                if (document.getElementById('ccHighlightsOnly')?.checked) refreshColorCorrectionPreview();
            }).catch(function () {
            });
        });
        var dithering = document.getElementById('dithering');
        dithering.addEventListener('change', async function () {
            var enabled = dithering.checked;
            dithering.disabled = true;
            try {
                await sendLiveChange(dithering.id, enabled);
            } catch {
                dithering.checked = !enabled;
            } finally {
                dithering.disabled = false;
            }
        });
        wireSmoothingControls();
        wireLdrControls();
        document.getElementById('addProfile').addEventListener('click', addProfile);
        wireSettingsLogo();
        initColorPicker();
        wireLivePreviewButton();
        wireColorCorrection();
        wireSelectChangeListeners();
        revealSettingsPage();
        return fetchJson('getConfig', {cache: 'no-store'});
    }).then(function (cfg) {
        state.lastConfig = cfg || {};
        fillForm(cfg);
        wireLutUpload();
        if (audioDevicesPending) {
            refreshAudioDevicesWhenReady(0);
        }
        syncLdrControls();
        refreshLdrLabel();
        initializeSatellites(cfg);
        syncSingleDeviceAvailability();
        refreshSerialPortSuggestions();
        syncMiscEffectFields();
        syncGammaControls();
        refreshSmoothingPreview();
        document.getElementById('improvDeviceName').value = cfg.outputDevice || '';
        syncMqttDiscoveryButtons();
        applyAutoOutputDevice();
        syncDeviceFromPrefs();
        return fetchJson('listProfiles');
    }).then(function (profilesData) {
        renderProfiles(profilesData);
    }).catch(function (err) {
        revealSettingsPage();
        showToast('Unable to load settings: ' + err.message, 'bg-danger text-white');
    });
    refreshDevices();
    pollServerStatus();
    setInterval(pollServerStatus, 1000);
    document.addEventListener('visibilitychange', function () {
        if (!document.hidden) {
            // Replace any request left pending while the mobile tab was suspended.
            pollServerStatus(true);
        }
    });
});
