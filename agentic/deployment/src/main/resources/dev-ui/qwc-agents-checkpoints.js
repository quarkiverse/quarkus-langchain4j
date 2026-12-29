import { LitElement, html, css, nothing } from 'lit';
import { JsonRpc } from 'jsonrpc';
import { RouterController } from 'router-controller';
import '@vaadin/button';
import '@vaadin/progress-bar';
import '@vaadin/select';
import '@vaadin/text-field';
import { goToAgentPage, rootIndexFor, rootKeyOf, syncAgentParams } from './agents-navigation.js';

const EVENTS = {
    CREATED: { label: 'Created', css: 'scope' },
    AGENT_COMPLETED: { label: 'Agent completed', css: 'ok' },
    AGENT_SKIPPED: { label: 'Agent skipped', css: 'scope' },
    SUSPENDED: { label: 'Suspended', css: 'warn' },
    CALL_ENDED: { label: 'Call ended', css: 'ok' },
    CALL_FAILED: { label: 'Call failed', css: 'fail' },
    ASYNC_COMPLETED: { label: 'Async completed', css: 'ok' },
    NAMED: { label: 'Named', css: 'info' },
    ROLLED_BACK: { label: 'Rolled back', css: 'info' },
    FORKED: { label: 'Forked', css: 'info' },
};

export class QwcAgentsCheckpoints extends LitElement {

    static styles = css`
        :host { display: flex; flex-direction: column; height: 100%; color: var(--lumo-body-text-color); }
        .toolbar { display: flex; align-items: flex-end; gap: 10px; padding: 10px 15px; flex-wrap: wrap; }
        .toolbar .root-name { font-weight: 600; align-self: center; }
        .content { flex: 1; overflow: auto; padding: 0 15px 15px; }
        .placeholder { padding: 20px; text-align: center; color: var(--lumo-secondary-text-color); }
        .message { border-radius: 4px; padding: 8px 12px; margin-bottom: 12px; font-size: 13px; word-break: break-word; }
        .message.ok { background: var(--lumo-success-color-10pct); border: 1px solid var(--lumo-success-color); }
        .message.fail { background: var(--lumo-error-color-10pct); border: 1px solid var(--lumo-error-color); }
        table { width: 100%; border-collapse: collapse; font-size: 13px; }
        th {
            text-align: left; padding: 6px 10px; font-size: 11px; color: var(--lumo-secondary-text-color);
            background: var(--lumo-contrast-5pct);
        }
        td { padding: 5px 10px; border-bottom: 1px solid var(--lumo-contrast-10pct); }
        td.actions { text-align: right; white-space: nowrap; }
        tr.discarded td:not(.actions) { opacity: .5; }
        .badge { padding: 2px 10px; border-radius: 12px; font-size: 11px; font-weight: 600; white-space: nowrap; }
        .badge.ok { background: var(--lumo-success-color-10pct); color: var(--lumo-success-text-color); }
        .badge.fail { background: var(--lumo-error-color-10pct); color: var(--lumo-error-text-color); }
        .badge.warn { background: var(--lumo-warning-color-10pct, var(--lumo-contrast-10pct)); }
        .badge.info { background: var(--lumo-primary-color-10pct); color: var(--lumo-primary-text-color); }
        .badge.scope { background: var(--lumo-contrast-10pct); }
        .confirm { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
        .confirm-row td { background: var(--lumo-contrast-5pct); }
    `;

    static properties = {
        _entries: { state: true },
        _selectedIndex: { state: true },
        _keepsCheckpoints: { state: true },
        _scopes: { state: true },
        _memoryId: { state: true },
        _pending: { state: true },
        _newMemoryId: { state: true },
        _running: { state: true },
        _message: { state: true },
        _loading: { state: true },
        _error: { state: true },
    };

    jsonRpc = new JsonRpc(this);
    routerController = new RouterController(this);

    constructor() {
        super();
        this._entries = [];
        this._selectedIndex = 0;
        this._keepsCheckpoints = true;
        this._scopes = [];
        this._memoryId = null;
        this._pending = null;
        this._newMemoryId = '';
        this._running = false;
        this._message = null;
        this._loading = true;
        this._error = null;
    }

    connectedCallback() {
        super.connectedCallback();
        this._loadEntries(this.routerController.getQueryParameter('root'));
    }

    _loadEntries(rootKey) {
        this._loading = true;
        this.jsonRpc.getRootAgentEntries()
            .then(response => {
                this._entries = response.result || [];
                this._selectedIndex = rootIndexFor(this._entries, rootKey);
                return this._loadCheckpoints();
            })
            .catch(error => this._fail(error));
    }

    _loadCheckpoints() {
        this._loading = true;
        this._error = null;
        const index = this._selectedIndex;
        return this.jsonRpc.getCheckpoints({ index })
            .then(response => {
                if (index !== this._selectedIndex) {
                    return;
                }
                const result = response.result;
                this._error = result.error || null;
                this._keepsCheckpoints = result.keepsCheckpoints !== false;
                this._scopes = result.scopes || [];
                if (!this._selectedScope()) {
                    this._memoryId = this._scopes.length > 0 ? this._scopes[0].memoryId : null;
                }
                this._loading = false;
            })
            .catch(error => this._fail(error));
    }

    _fail(error) {
        this._error = error && error.message ? error.message : String(error);
        this._loading = false;
    }

    _selectedEntry() {
        return this._entries.find(e => e.index === this._selectedIndex) || null;
    }

    _selectedScope() {
        return this._scopes.find(s => s.memoryId === this._memoryId) || null;
    }

    _refresh() {
        this._pending = null;
        this._message = null;
        this._loadEntries(rootKeyOf(this._selectedEntry()));
    }

    _onRootSelected(e) {
        const index = parseInt(e.target.value, 10);
        if (!isNaN(index) && index !== this._selectedIndex) {
            this._selectedIndex = index;
            this._scopes = [];
            this._memoryId = null;
            this._pending = null;
            this._message = null;
            syncAgentParams(rootKeyOf(this._selectedEntry()), null);
            this._loadCheckpoints();
        }
    }

    _onScopeSelected(e) {
        if (e.target.value && e.target.value !== this._memoryId) {
            this._memoryId = e.target.value;
            this._pending = null;
            this._message = null;
        }
    }

    _ask(action, id) {
        this._pending = { action, id };
        this._newMemoryId = action === 'fork' && isNaN(this._memoryId) ? this._memoryId + '-fork' : '';
        this._message = null;
    }

    _confirm() {
        const { action, id } = this._pending;
        const params = { rootKey: rootKeyOf(this._selectedEntry()), memoryId: this._memoryId, checkpointId: id };
        const target = action === 'fork' ? this._newMemoryId.trim() : this._memoryId;
        const call = action === 'fork'
            ? this.jsonRpc.forkCheckpoint({ ...params, newMemoryId: target })
            : this.jsonRpc.rollbackToCheckpoint(params);
        this._running = true;
        call.then(response => {
            if (!response.result.success) {
                this._message = { success: false, text: response.result.error };
                return null;
            }
            this._pending = null;
            this._message = {
                success: true,
                text: action === 'fork'
                    ? `Checkpoint ${id} was forked. Invoke the agent with the memory id "${target}" to go on from it.`
                    : `Rolled back to checkpoint ${id}. Invoke the agent with the memory id "${target}" to go on from it.`,
            };
            this._memoryId = target;
            return this._loadCheckpoints();
        }).catch(error => {
            this._message = { success: false, text: error && error.message ? error.message : String(error) };
        }).finally(() => {
            this._running = false;
        });
    }

    _openTesting() {
        goToAgentPage(this.routerController, 'qwc-agents-testing.js', rootKeyOf(this._selectedEntry()), null);
    }

    render() {
        return html`
            ${this._renderToolbar()}
            <div class="content">
                ${this._message ? html`
                    <div class="message ${this._message.success ? 'ok' : 'fail'}">
                        ${this._message.text}
                        ${this._message.success ? html`
                            <vaadin-button theme="small tertiary" @click="${() => this._openTesting()}">Open Testing</vaadin-button>
                        ` : nothing}
                    </div>` : nothing}
                ${this._loading && this._scopes.length === 0
                    ? html`<vaadin-progress-bar indeterminate></vaadin-progress-bar>`
                    : this._error ? html`<div class="placeholder">${this._error}</div>`
                    : this._renderCheckpoints()}
            </div>
        `;
    }

    _renderToolbar() {
        const roots = this._entries.map(e => ({ label: e.typeName, value: String(e.index) }));
        const scopes = this._scopes.map(s => ({ label: s.memoryId, value: s.memoryId }));
        return html`
            <div class="toolbar">
                ${roots.length > 1 ? html`
                    <vaadin-select label="Root agent" .items="${roots}" .value="${String(this._selectedIndex)}"
                        @value-changed="${this._onRootSelected}"></vaadin-select>
                ` : roots.length === 1 ? html`<span class="root-name">${roots[0].label}</span>` : nothing}
                ${scopes.length > 0 ? html`
                    <vaadin-select label="Memory id" .items="${scopes}" .value="${this._memoryId || ''}"
                        @value-changed="${this._onScopeSelected}"></vaadin-select>
                ` : nothing}
                <vaadin-button theme="small" @click="${() => this._refresh()}">Refresh</vaadin-button>
            </div>
        `;
    }

    _renderCheckpoints() {
        if (this._entries.length === 0) {
            return html`<div class="placeholder">No root agents detected.</div>`;
        }
        if (!this._keepsCheckpoints) {
            return html`<div class="placeholder">The scopes of this agent have no checkpoints. Declare an
                <code>AgenticScopeCheckpointStore</code> bean, such as an <code>InMemoryAgenticScopeStore</code>, to keep them.</div>`;
        }
        const scope = this._selectedScope();
        if (!scope) {
            return html`<div class="placeholder">No checkpoints yet. Invoke the agent with a memory id, then refresh.</div>`;
        }
        return html`
            <table>
                <thead><tr><th>#</th><th>Event</th><th>Agent</th><th>Details</th><th>Time</th><th></th></tr></thead>
                <tbody>${[...scope.checkpoints].reverse().map(c => this._renderCheckpoint(c))}</tbody>
            </table>
        `;
    }

    _renderCheckpoint(checkpoint) {
        const event = EVENTS[checkpoint.event] || { label: checkpoint.event, css: 'scope' };
        const pending = this._pending && this._pending.id === checkpoint.id;
        return html`
            <tr class="${checkpoint.current ? '' : 'discarded'}"
                title="${checkpoint.current ? '' : 'Not part of the current state: discarded by a rollback, or its tools were compensated'}">
                <td>${checkpoint.id}</td>
                <td><span class="badge ${event.css}">${event.label}</span></td>
                <td>${checkpoint.agentName || ''}</td>
                <td>${this._details(checkpoint)}</td>
                <td>${new Date(checkpoint.createdAtMillis).toLocaleTimeString()}</td>
                <td class="actions">
                    <vaadin-button theme="small tertiary" ?disabled="${this._running}"
                        @click="${() => this._ask('rollback', checkpoint.id)}">Rollback</vaadin-button>
                    <vaadin-button theme="small tertiary" ?disabled="${this._running}"
                        @click="${() => this._ask('fork', checkpoint.id)}">Fork</vaadin-button>
                </td>
            </tr>
            ${pending ? this._renderConfirmation() : nothing}
        `;
    }

    _details(checkpoint) {
        if (checkpoint.event === 'ROLLED_BACK') {
            return `to checkpoint ${checkpoint.sourceId}`;
        }
        if (checkpoint.event === 'FORKED') {
            return `from checkpoint ${checkpoint.sourceId} of ${checkpoint.sourceMemoryId}`;
        }
        return checkpoint.name || '';
    }

    _renderConfirmation() {
        const fork = this._pending.action === 'fork';
        return html`
            <tr class="confirm-row"><td colspan="6"><div class="confirm">
                ${fork ? html`
                    <vaadin-text-field label="New memory id" .value="${this._newMemoryId}"
                        @input="${e => { this._newMemoryId = e.target.value; }}"></vaadin-text-field>
                ` : html`<span>Roll back to checkpoint ${this._pending.id}? What the tools of the later steps did is not undone.</span>`}
                <vaadin-button theme="small primary" ?disabled="${this._running || (fork && !this._newMemoryId.trim())}"
                    @click="${() => this._confirm()}">${fork ? 'Create fork' : 'Confirm rollback'}</vaadin-button>
                <vaadin-button theme="small" ?disabled="${this._running}"
                    @click="${() => { this._pending = null; this._message = null; }}">Cancel</vaadin-button>
            </div></td></tr>
        `;
    }
}

customElements.define('qwc-agents-checkpoints', QwcAgentsCheckpoints);
