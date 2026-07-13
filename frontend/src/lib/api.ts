const API_BASE = '';

export interface DocumentSummary {
	id: string;
	name: string;
	version: number;
	module: string | null;
	category: string | null;
	uploadDate: string;
	status: string;
	pageCount: number | null;
}

export interface DocumentStatus {
	documentId: string;
	documentStatus: string;
	jobStatus: string | null;
	jobStage: string | null;
	error: string | null;
}

export interface SearchResult {
	documentId: string;
	documentName: string;
	version: number;
	pageNumber: number;
	snippet: string;
	chunkId: string;
}

export interface Citation {
	documentId: string;
	documentName: string;
	pageNumber: number;
	chunkId: string;
}

export interface ChatResponse {
	answer: string;
	citations: Citation[];
}

export interface AdminStatus {
	pendingJobs: number;
	processingJobs: number;
	failedJobs: number;
	failedJobDetails: { jobId: string; documentId: string; error: string }[];
	totalDocuments: number;
	storageBytes: number;
}

async function json<T>(res: Response): Promise<T> {
	if (!res.ok) {
		let body: unknown;
		try {
			body = await res.json();
		} catch {
			body = await res.text();
		}
		throw { status: res.status, body };
	}
	return res.json() as Promise<T>;
}

export async function uploadDocument(
	file: File,
	opts: { module?: string; category?: string; replace?: boolean } = {}
): Promise<{ status: number; data: DocumentSummary | any }> {
	const form = new FormData();
	form.append('file', file);
	if (opts.module) form.append('module', opts.module);
	if (opts.category) form.append('category', opts.category);
	if (opts.replace) form.append('replace', 'true');
	const res = await fetch(`${API_BASE}/api/v1/documents`, { method: 'POST', body: form });
	const data = await res.json();
	return { status: res.status, data };
}

export function listDocuments(): Promise<DocumentSummary[]> {
	return fetch(`${API_BASE}/api/v1/documents?size=100`)
		.then((r) => json<{ items: DocumentSummary[] }>(r))
		.then((page) => page.items);
}

export function getDocumentStatus(id: string): Promise<DocumentStatus> {
	return fetch(`${API_BASE}/api/v1/documents/${id}/status`).then((r) => json(r));
}

export function documentFileUrl(id: string): string {
	return `${API_BASE}/api/v1/documents/${id}/file`;
}

export async function deleteDocument(id: string): Promise<void> {
	const res = await fetch(`${API_BASE}/api/v1/documents/${id}`, { method: 'DELETE' });
	if (!res.ok) {
		throw new Error(`Failed to delete document (status ${res.status})`);
	}
}

export function search(q: string, module?: string, category?: string): Promise<SearchResult[]> {
	const params = new URLSearchParams({ q });
	if (module) params.set('module', module);
	if (category) params.set('category', category);
	return fetch(`${API_BASE}/api/v1/search?${params.toString()}`)
		.then((r) => json<{ items: SearchResult[] }>(r))
		.then((page) => page.items);
}

export function chat(question: string): Promise<ChatResponse> {
	return fetch(`${API_BASE}/api/v1/chat`, {
		method: 'POST',
		headers: { 'Content-Type': 'application/json' },
		body: JSON.stringify({ question })
	}).then((r) => json(r));
}

export function adminStatus(): Promise<AdminStatus> {
	return fetch(`${API_BASE}/api/v1/admin/status`).then((r) => json(r));
}
