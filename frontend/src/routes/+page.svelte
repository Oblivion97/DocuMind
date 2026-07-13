<script lang="ts">
	import {
		uploadDocument,
		listDocuments,
		getDocumentStatus,
		deleteDocument,
		search as apiSearch,
		chat as apiChat,
		adminStatus,
		type DocumentSummary,
		type SearchResult,
		type Citation,
		type AdminStatus
	} from '$lib/api';
	import PdfViewer from '$lib/PdfViewer.svelte';

	let documents = $state<DocumentSummary[]>([]);
	let uploadMessage = $state('');
	let uploadError = $state(false);
	let uploading = $state(false);
	let confirmDeleteId = $state<string | null>(null);
	let deletingId = $state<string | null>(null);

	let searchQuery = $state('');
	let searchResults = $state<SearchResult[]>([]);
	let searching = $state(false);
	let searched = $state(false);

	let chatQuestion = $state('');
	let chatAnswer = $state('');
	let chatCitations = $state<Citation[]>([]);
	let asking = $state(false);

	let admin = $state<AdminStatus | null>(null);

	let viewerDocId = $state<string | null>(null);
	let viewerPage = $state(1);

	async function refreshDocuments() {
		documents = await listDocuments();
	}

	async function refreshAdmin() {
		admin = await adminStatus();
	}

	refreshDocuments();
	refreshAdmin();

	async function handleUpload(e: Event) {
		const input = e.target as HTMLInputElement;
		const file = input.files?.[0];
		if (!file) return;
		uploading = true;
		uploadMessage = '';
		uploadError = false;
		try {
			let { status, data } = await uploadDocument(file);
			if (status === 409) {
				// A document with this exact content already exists — replace it with a new
				// version rather than blocking the user with an error they can't act on.
				({ status, data } = await uploadDocument(file, { replace: true }));
			}
			if (status === 201) {
				uploadMessage = `Uploaded "${data.name}" (v${data.version}) — status: ${data.status}`;
				await refreshDocuments();
				pollStatus(data.id);
			} else {
				uploadError = true;
				uploadMessage = `Upload failed: ${data.error?.message ?? JSON.stringify(data)}`;
			}
		} finally {
			uploading = false;
			input.value = '';
		}
	}

	async function pollStatus(id: string) {
		const interval = setInterval(async () => {
			const s = await getDocumentStatus(id);
			documents = documents.map((d) => (d.id === id ? { ...d, status: s.documentStatus } : d));
			if (s.documentStatus === 'ready' || s.documentStatus === 'failed') {
				clearInterval(interval);
				await refreshDocuments();
				await refreshAdmin();
			}
		}, 3000);
	}

	function requestDelete(id: string) {
		confirmDeleteId = id;
	}

	function cancelDelete() {
		confirmDeleteId = null;
	}

	async function confirmDelete(id: string) {
		deletingId = id;
		try {
			await deleteDocument(id);
			documents = documents.filter((d) => d.id !== id);
			await refreshAdmin();
		} finally {
			deletingId = null;
			confirmDeleteId = null;
		}
	}

	async function handleSearch(e: Event) {
		e.preventDefault();
		if (!searchQuery.trim()) return;
		searching = true;
		try {
			searchResults = await apiSearch(searchQuery);
			searched = true;
		} finally {
			searching = false;
		}
	}

	async function handleChat(e: Event) {
		e.preventDefault();
		if (!chatQuestion.trim()) return;
		asking = true;
		chatAnswer = '';
		chatCitations = [];
		try {
			const res = await apiChat(chatQuestion);
			chatAnswer = res.answer;
			chatCitations = res.citations;
		} finally {
			asking = false;
		}
	}

	function openViewer(documentId: string, pageNumber: number) {
		viewerDocId = documentId;
		viewerPage = pageNumber;
	}

	function closeViewer() {
		viewerDocId = null;
	}

	function formatBytes(bytes: number): string {
		if (!bytes) return '0 B';
		const units = ['B', 'KB', 'MB', 'GB'];
		const i = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
		return `${(bytes / 1024 ** i).toFixed(i === 0 ? 0 : 1)} ${units[i]}`;
	}

	function statusVariant(status: string): string {
		switch (status) {
			case 'ready':
				return 'success';
			case 'failed':
				return 'danger';
			case 'pending':
				return 'neutral';
			default:
				return 'progress';
		}
	}
</script>

<div class="app-shell">
	<header class="topbar">
		<div class="brand">
			<span class="brand-mark" aria-hidden="true">D</span>
			<div class="brand-text">
				<span class="brand-name">DocuMind</span>
				<span class="brand-tag">AI Document Knowledge Base</span>
			</div>
		</div>

		{#if admin}
			<div class="stat-strip" data-testid="admin-section">
				<div class="stat" data-testid="admin-pending">
					<span class="stat-value">{admin.pendingJobs}</span>
					<span class="stat-label">Pending jobs: {admin.pendingJobs}</span>
				</div>
				<div class="stat" data-testid="admin-processing">
					<span class="stat-value">{admin.processingJobs}</span>
					<span class="stat-label">Processing jobs: {admin.processingJobs}</span>
				</div>
				<div class="stat" class:stat-alert={admin.failedJobs > 0} data-testid="admin-failed">
					<span class="stat-value">{admin.failedJobs}</span>
					<span class="stat-label">Failed jobs: {admin.failedJobs}</span>
				</div>
				<div class="stat" data-testid="admin-total-documents">
					<span class="stat-value">{admin.totalDocuments}</span>
					<span class="stat-label">Total documents: {admin.totalDocuments}</span>
				</div>
				<div class="stat" data-testid="admin-storage">
					<span class="stat-value">{formatBytes(admin.storageBytes)}</span>
					<span class="stat-label">Storage bytes: {admin.storageBytes}</span>
				</div>
			</div>
		{/if}
	</header>

	<main class="layout">
		<aside class="sidebar">
			<section class="panel" data-testid="upload-section">
				<div class="panel-header">
					<h2>Upload</h2>
				</div>
				<div class="panel-body">
					<label class="dropzone" class:is-busy={uploading}>
						<input
							type="file"
							accept="application/pdf"
							onchange={handleUpload}
							disabled={uploading}
							data-testid="upload-input"
						/>
						{#if uploading}
							<span class="spinner spinner-lg" aria-hidden="true"></span>
							<span class="dropzone-title">Uploading…</span>
						{:else}
							<span class="dropzone-icon" aria-hidden="true">⇪</span>
							<span class="dropzone-title">Drop a PDF here</span>
							<span class="dropzone-browse">or <span class="dropzone-browse-link">browse files</span></span>
							<span class="dropzone-hint">PDF only</span>
						{/if}
					</label>
					{#if uploadMessage}
						<p class="notice" class:notice-error={uploadError} data-testid="upload-message">
							{uploadMessage}
						</p>
					{/if}
				</div>
			</section>

			<section class="panel panel-grow">
				<div class="panel-header">
					<h2>Documents</h2>
					<span class="count-badge">{documents.length}</span>
				</div>
				<div class="panel-body panel-scroll">
					{#if documents.length === 0}
						<p class="empty-state">No documents yet — upload a PDF to get started.</p>
					{:else}
						<ul class="doc-list" data-testid="document-list">
							{#each documents as doc (doc.id)}
								<li class="doc-item">
									{#if confirmDeleteId === doc.id}
										<div class="doc-confirm">
											<span class="doc-confirm-text">Remove "{doc.name}"?</span>
											<div class="doc-confirm-actions">
												<button
													class="btn-tiny btn-tiny-danger"
													disabled={deletingId === doc.id}
													onclick={() => confirmDelete(doc.id)}
													data-testid="doc-delete-confirm-{doc.id}"
												>
													{deletingId === doc.id ? 'Removing…' : 'Remove'}
												</button>
												<button class="btn-tiny" onclick={cancelDelete}>Cancel</button>
											</div>
										</div>
									{:else}
										<div class="doc-item-main">
											<span class="doc-name">{doc.name}</span>
											<span class="doc-version">v{doc.version}</span>
										</div>
										<span
											class="badge badge-{statusVariant(doc.status)}"
											data-testid="doc-status-{doc.id}"
										>
											{doc.status}
										</span>
										<button
											class="doc-remove"
											title="Remove document"
											aria-label="Remove {doc.name}"
											onclick={() => requestDelete(doc.id)}
											data-testid="doc-delete-{doc.id}"
										>
											×
										</button>
									{/if}
								</li>
							{/each}
						</ul>
					{/if}
				</div>
			</section>
		</aside>

		<div class="content">
			<section class="panel" data-testid="search-section">
				<div class="panel-header">
					<div>
						<h2>Search</h2>
						<p class="panel-subtitle">
							Lists the actual passages that match your keywords — you read the source
							text and jump to the page yourself.
						</p>
					</div>
				</div>
				<div class="panel-body">
					<form class="input-row" onsubmit={handleSearch}>
						<input
							type="text"
							bind:value={searchQuery}
							placeholder="Search across all documents…"
							data-testid="search-input"
						/>
						<button type="submit" class="btn btn-primary" disabled={searching}>
							{searching ? 'Searching…' : 'Search'}
						</button>
					</form>

					{#if searched && !searching && searchResults.length === 0}
						<p class="empty-state">No results for "{searchQuery}".</p>
					{/if}

					<ul class="result-list" data-testid="search-results">
						{#each searchResults as r (r.chunkId)}
							<li class="result-card" data-testid="search-result">
								<button class="link result-title" onclick={() => openViewer(r.documentId, r.pageNumber)}>
									{r.documentName}
									<span class="page-tag">p.{r.pageNumber}</span>
								</button>
								<div class="snippet">{@html r.snippet}</div>
							</li>
						{/each}
					</ul>
				</div>
			</section>

			<section class="panel" data-testid="chat-section">
				<div class="panel-header">
					<div>
						<h2>AI Chat</h2>
						<p class="panel-subtitle">
							Unlike Search above, this writes a direct answer in plain sentences —
							the AI reads the matching passages for you and cites which document/page
							each part of the answer came from.
						</p>
					</div>
				</div>
				<div class="panel-body">
					<form class="input-row" onsubmit={handleChat}>
						<input
							type="text"
							bind:value={chatQuestion}
							placeholder="Ask anything about your documents…"
							data-testid="chat-input"
						/>
						<button type="submit" class="btn btn-primary" disabled={asking}>
							{asking ? 'Thinking…' : 'Ask'}
						</button>
					</form>

					{#if asking}
						<p class="thinking"><span class="spinner" aria-hidden="true"></span> Thinking…</p>
					{/if}

					{#if chatAnswer}
						<div class="answer-card">
							<p data-testid="chat-answer">{chatAnswer}</p>
							{#if chatCitations.length > 0}
								<div class="citation-row" data-testid="chat-citations">
									{#each chatCitations as c (c.chunkId)}
										<button
											class="citation-pill"
											data-testid="chat-citation"
											onclick={() => openViewer(c.documentId, c.pageNumber)}
										>
											{c.documentName} · p.{c.pageNumber}
										</button>
									{/each}
								</div>
							{/if}
						</div>
					{/if}
				</div>
			</section>
		</div>
	</main>
</div>

{#if viewerDocId}
	<PdfViewer documentId={viewerDocId} pageNumber={viewerPage} onClose={closeViewer} />
{/if}

<style>
	:global(:root) {
		--color-bg: #f4f5f8;
		--color-surface: #ffffff;
		--color-border: #e2e5ea;
		--color-text: #1a1d23;
		--color-text-muted: #62697a;
		--color-primary: #3454d1;
		--color-primary-hover: #2941ab;
		--color-success-bg: #e4f7ec;
		--color-success-text: #0f7a4c;
		--color-danger-bg: #fdeaea;
		--color-danger-text: #c22a2a;
		--color-neutral-bg: #eef0f4;
		--color-neutral-text: #565d6d;
		--color-progress-bg: #e8eefc;
		--color-progress-text: #3454d1;
		--shadow-sm: 0 1px 2px rgba(16, 24, 40, 0.05);
		--shadow-md: 0 4px 12px rgba(16, 24, 40, 0.08);
		--radius: 10px;
	}

	@media (prefers-color-scheme: dark) {
		:global(:root) {
			--color-bg: #14161c;
			--color-surface: #1c1f27;
			--color-border: #2b2f3a;
			--color-text: #eceef2;
			--color-text-muted: #9aa1b1;
			--color-primary: #6d87f2;
			--color-primary-hover: #8497f5;
			--color-success-bg: #103826;
			--color-success-text: #4fd68f;
			--color-danger-bg: #3a1c1c;
			--color-danger-text: #f28282;
			--color-neutral-bg: #262a34;
			--color-neutral-text: #a7adba;
			--color-progress-bg: #202a45;
			--color-progress-text: #93a7f7;
		}
	}

	:global(body) {
		margin: 0;
		background: var(--color-bg);
		color: var(--color-text);
		font-family:
			'Inter',
			-apple-system,
			BlinkMacSystemFont,
			'Segoe UI',
			Roboto,
			sans-serif;
	}

	.app-shell {
		min-height: 100vh;
		display: flex;
		flex-direction: column;
	}

	.topbar {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 1.5rem;
		flex-wrap: wrap;
		padding: 0.85rem 1.75rem;
		background: var(--color-surface);
		border-bottom: 1px solid var(--color-border);
		position: sticky;
		top: 0;
		z-index: 10;
	}

	.brand {
		display: flex;
		align-items: center;
		gap: 0.65rem;
	}

	.brand-mark {
		display: inline-flex;
		align-items: center;
		justify-content: center;
		width: 34px;
		height: 34px;
		border-radius: 8px;
		background: var(--color-primary);
		color: #fff;
		font-weight: 700;
		font-size: 1rem;
	}

	.brand-text {
		display: flex;
		flex-direction: column;
		line-height: 1.15;
	}

	.brand-name {
		font-weight: 700;
		font-size: 1.05rem;
	}

	.brand-tag {
		font-size: 0.72rem;
		color: var(--color-text-muted);
	}

	.stat-strip {
		display: flex;
		gap: 1.5rem;
		flex-wrap: wrap;
	}

	.stat {
		display: flex;
		flex-direction: column;
		align-items: flex-end;
		min-width: 3rem;
	}

	.stat-value {
		font-weight: 700;
		font-size: 1.05rem;
		line-height: 1.1;
	}

	.stat-alert .stat-value {
		color: var(--color-danger-text);
	}

	.stat-label {
		font-size: 0;
		width: 0;
		height: 0;
		overflow: hidden;
		position: absolute;
	}

	.stat-strip .stat:nth-child(1)::before {
		content: 'Pending';
	}
	.stat-strip .stat:nth-child(2)::before {
		content: 'Processing';
	}
	.stat-strip .stat:nth-child(3)::before {
		content: 'Failed';
	}
	.stat-strip .stat:nth-child(4)::before {
		content: 'Documents';
	}
	.stat-strip .stat:nth-child(5)::before {
		content: 'Storage';
	}

	.stat::before {
		font-size: 0.68rem;
		text-transform: uppercase;
		letter-spacing: 0.04em;
		color: var(--color-text-muted);
	}

	.layout {
		flex: 1;
		display: grid;
		grid-template-columns: 320px 1fr;
		gap: 1.25rem;
		padding: 1.25rem 1.75rem 2rem;
		max-width: 1280px;
		width: 100%;
		margin: 0 auto;
		box-sizing: border-box;
	}

	.sidebar,
	.content {
		display: flex;
		flex-direction: column;
		gap: 1.25rem;
		min-width: 0;
	}

	.sidebar {
		position: sticky;
		top: 4.5rem;
		align-self: start;
		max-height: calc(100vh - 5.5rem);
	}

	.panel {
		background: var(--color-surface);
		border: 1px solid var(--color-border);
		border-radius: var(--radius);
		box-shadow: var(--shadow-sm);
		display: flex;
		flex-direction: column;
		flex-shrink: 0;
		overflow: hidden;
	}

	.panel-grow {
		flex: 1 1 auto;
		min-height: 0;
	}

	.panel-header {
		display: flex;
		align-items: center;
		justify-content: space-between;
		padding: 0.9rem 1.1rem;
		border-bottom: 1px solid var(--color-border);
	}

	.panel-header h2 {
		margin: 0;
		font-size: 0.95rem;
		font-weight: 600;
	}

	.panel-subtitle {
		margin: 0.2rem 0 0;
		font-size: 0.78rem;
		color: var(--color-text-muted);
	}

	.count-badge {
		font-size: 0.75rem;
		font-weight: 600;
		color: var(--color-text-muted);
		background: var(--color-neutral-bg);
		border-radius: 999px;
		padding: 0.1rem 0.55rem;
	}

	.panel-body {
		padding: 1.1rem;
		display: flex;
		flex-direction: column;
		gap: 0.85rem;
	}

	.panel-scroll {
		overflow-y: auto;
	}

	.dropzone {
		position: relative;
		display: flex;
		flex-direction: column;
		align-items: center;
		justify-content: center;
		gap: 0.3rem;
		min-height: 8.5rem;
		padding: 1.5rem 1rem;
		border: 1.5px dashed var(--color-border);
		border-radius: var(--radius);
		background: var(--color-bg);
		color: var(--color-text-muted);
		font-size: 0.82rem;
		cursor: pointer;
		text-align: center;
		box-sizing: border-box;
		transition: border-color 0.15s ease, background 0.15s ease;
	}

	.dropzone:hover {
		border-color: var(--color-primary);
		background: var(--color-progress-bg);
	}

	.dropzone.is-busy {
		cursor: default;
		border-color: var(--color-primary);
	}

	.dropzone-icon {
		font-size: 1.6rem;
		line-height: 1;
	}

	.dropzone-title {
		font-weight: 600;
		color: var(--color-text);
		font-size: 0.88rem;
	}

	.dropzone-browse-link {
		color: var(--color-primary);
		font-weight: 600;
	}

	.dropzone-hint {
		font-size: 0.72rem;
		color: var(--color-text-muted);
		opacity: 0.8;
	}

	.spinner-lg {
		width: 1.4rem;
		height: 1.4rem;
		border-width: 3px;
	}

	.dropzone input[type='file'] {
		position: absolute;
		inset: 0;
		width: 100%;
		height: 100%;
		opacity: 0;
		cursor: pointer;
	}

	.notice {
		margin: 0;
		font-size: 0.82rem;
		padding: 0.55rem 0.7rem;
		border-radius: 8px;
		background: var(--color-success-bg);
		color: var(--color-success-text);
	}

	.notice-error {
		background: var(--color-danger-bg);
		color: var(--color-danger-text);
	}

	.empty-state {
		color: var(--color-text-muted);
		font-size: 0.85rem;
		margin: 0.25rem 0;
	}

	.doc-list {
		list-style: none;
		margin: 0;
		padding: 0;
		display: flex;
		flex-direction: column;
		gap: 0.5rem;
	}

	.doc-item {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 0.4rem;
		padding: 0.55rem 0.65rem;
		border-radius: 8px;
		background: var(--color-bg);
	}

	.doc-remove {
		flex-shrink: 0;
		width: 1.4rem;
		height: 1.4rem;
		display: flex;
		align-items: center;
		justify-content: center;
		border: none;
		border-radius: 6px;
		background: transparent;
		color: var(--color-text-muted);
		font-size: 1.1rem;
		line-height: 1;
		cursor: pointer;
	}

	.doc-remove:hover {
		background: var(--color-danger-bg);
		color: var(--color-danger-text);
	}

	.doc-confirm {
		display: flex;
		align-items: center;
		justify-content: space-between;
		gap: 0.5rem;
		width: 100%;
	}

	.doc-confirm-text {
		font-size: 0.78rem;
		color: var(--color-text);
		overflow: hidden;
		text-overflow: ellipsis;
		white-space: nowrap;
	}

	.doc-confirm-actions {
		display: flex;
		gap: 0.35rem;
		flex-shrink: 0;
	}

	.btn-tiny {
		border: 1px solid var(--color-border);
		background: var(--color-surface);
		color: var(--color-text);
		border-radius: 6px;
		padding: 0.2rem 0.55rem;
		font-size: 0.72rem;
		font-weight: 600;
		cursor: pointer;
	}

	.btn-tiny-danger {
		border-color: transparent;
		background: var(--color-danger-text);
		color: #fff;
	}

	.btn-tiny:disabled {
		opacity: 0.6;
		cursor: default;
	}

	.doc-item-main {
		display: flex;
		flex-direction: column;
		min-width: 0;
	}

	.doc-name {
		font-size: 0.85rem;
		font-weight: 500;
		white-space: nowrap;
		overflow: hidden;
		text-overflow: ellipsis;
	}

	.doc-version {
		font-size: 0.72rem;
		color: var(--color-text-muted);
	}

	.badge {
		flex-shrink: 0;
		font-size: 0.7rem;
		font-weight: 600;
		text-transform: uppercase;
		letter-spacing: 0.02em;
		padding: 0.2rem 0.55rem;
		border-radius: 999px;
	}

	.badge-success {
		background: var(--color-success-bg);
		color: var(--color-success-text);
	}

	.badge-danger {
		background: var(--color-danger-bg);
		color: var(--color-danger-text);
	}

	.badge-neutral {
		background: var(--color-neutral-bg);
		color: var(--color-neutral-text);
	}

	.badge-progress {
		background: var(--color-progress-bg);
		color: var(--color-progress-text);
	}

	.input-row {
		display: flex;
		gap: 0.6rem;
	}

	.input-row input {
		flex: 1;
		padding: 0.6rem 0.75rem;
		border: 1px solid var(--color-border);
		border-radius: 8px;
		background: var(--color-bg);
		color: var(--color-text);
		font-size: 0.9rem;
	}

	.input-row input:focus {
		outline: none;
		border-color: var(--color-primary);
		box-shadow: 0 0 0 3px var(--color-progress-bg);
	}

	.btn {
		border: none;
		border-radius: 8px;
		padding: 0.6rem 1.1rem;
		font-size: 0.9rem;
		font-weight: 600;
		cursor: pointer;
		white-space: nowrap;
	}

	.btn:disabled {
		opacity: 0.6;
		cursor: default;
	}

	.btn-primary {
		background: var(--color-primary);
		color: #fff;
	}

	.btn-primary:hover:not(:disabled) {
		background: var(--color-primary-hover);
	}

	.link {
		background: none;
		border: none;
		color: var(--color-primary);
		cursor: pointer;
		padding: 0;
		font: inherit;
		text-align: left;
	}

	.link:hover {
		text-decoration: underline;
	}

	.result-list {
		list-style: none;
		margin: 0;
		padding: 0;
		display: flex;
		flex-direction: column;
		gap: 0.75rem;
	}

	.result-card {
		padding: 0.75rem 0.85rem;
		border: 1px solid var(--color-border);
		border-radius: 8px;
		background: var(--color-bg);
	}

	.result-title {
		display: flex;
		align-items: center;
		gap: 0.5rem;
		font-weight: 600;
		font-size: 0.9rem;
		margin-bottom: 0.35rem;
	}

	.page-tag {
		font-size: 0.72rem;
		font-weight: 600;
		color: var(--color-text-muted);
		background: var(--color-neutral-bg);
		border-radius: 999px;
		padding: 0.1rem 0.5rem;
	}

	.snippet {
		color: var(--color-text-muted);
		font-size: 0.85rem;
		line-height: 1.5;
	}

	.snippet :global(b) {
		color: var(--color-text);
		background: var(--color-progress-bg);
		border-radius: 3px;
		padding: 0 0.15rem;
	}

	.thinking {
		display: flex;
		align-items: center;
		gap: 0.5rem;
		color: var(--color-text-muted);
		font-size: 0.85rem;
		margin: 0;
	}

	.answer-card {
		border: 1px solid var(--color-border);
		border-radius: 8px;
		background: var(--color-bg);
		padding: 0.9rem 1rem;
		display: flex;
		flex-direction: column;
		gap: 0.7rem;
	}

	.answer-card p {
		margin: 0;
		font-size: 0.92rem;
		line-height: 1.55;
	}

	.citation-row {
		display: flex;
		flex-wrap: wrap;
		gap: 0.5rem;
	}

	.citation-pill {
		border: 1px solid var(--color-border);
		background: var(--color-surface);
		color: var(--color-primary);
		border-radius: 999px;
		padding: 0.3rem 0.8rem;
		font-size: 0.78rem;
		font-weight: 600;
		cursor: pointer;
	}

	.citation-pill:hover {
		border-color: var(--color-primary);
		background: var(--color-progress-bg);
	}

	.spinner {
		display: inline-block;
		width: 0.9rem;
		height: 0.9rem;
		border: 2px solid var(--color-progress-bg);
		border-top-color: var(--color-primary);
		border-radius: 50%;
		animation: spin 0.7s linear infinite;
	}

	@keyframes spin {
		to {
			transform: rotate(360deg);
		}
	}

	@media (max-width: 860px) {
		.layout {
			grid-template-columns: 1fr;
		}
		.sidebar {
			position: static;
			max-height: none;
		}
	}
</style>
