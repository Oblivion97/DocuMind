<script lang="ts">
	import { onMount } from 'svelte';
	import { documentFileUrl } from './api';

	let { documentId, pageNumber, onClose }: {
		documentId: string;
		pageNumber: number;
		onClose: () => void;
	} = $props();

	let canvas: HTMLCanvasElement;
	let currentPage = $state(pageNumber);
	let numPages = $state(0);
	let loading = $state(true);
	let loadError = $state('');
	let pdfDoc: any = null;

	async function renderPage(num: number) {
		if (!pdfDoc) return;
		const page = await pdfDoc.getPage(num);
		const viewport = page.getViewport({ scale: 1.4 });
		canvas.width = viewport.width;
		canvas.height = viewport.height;
		const ctx = canvas.getContext('2d')!;
		await page.render({ canvasContext: ctx, viewport }).promise;
		currentPage = num;
	}

	onMount(async () => {
		const pdfjsLib = await import('pdfjs-dist');
		pdfjsLib.GlobalWorkerOptions.workerSrc = new URL(
			'pdfjs-dist/build/pdf.worker.mjs',
			import.meta.url
		).toString();

		try {
			const loadingTask = pdfjsLib.getDocument({ url: documentFileUrl(documentId) });
			pdfDoc = await loadingTask.promise;
			numPages = pdfDoc.numPages;
			loading = false;
			await renderPage(pageNumber);
		} catch (err) {
			loading = false;
			loadError = err instanceof Error ? err.message : 'Failed to load PDF.';
		}
	});

	function prevPage() {
		if (currentPage > 1) renderPage(currentPage - 1);
	}
	function nextPage() {
		if (currentPage < numPages) renderPage(currentPage + 1);
	}
</script>

<div class="overlay" data-testid="pdf-viewer-overlay">
	<div class="viewer">
		<div class="toolbar">
			<button onclick={onClose} data-testid="pdf-close">Close</button>
			<button onclick={prevPage} disabled={currentPage <= 1}>Prev</button>
			<span data-testid="pdf-current-page">Page {currentPage} / {numPages}</span>
			<button onclick={nextPage} disabled={currentPage >= numPages}>Next</button>
		</div>
		{#if loading}
			<p>Loading PDF…</p>
		{:else if loadError}
			<p data-testid="pdf-load-error">Couldn't load this PDF: {loadError}</p>
		{/if}
		<div class="canvas-wrap">
			<canvas bind:this={canvas}></canvas>
		</div>
	</div>
</div>

<style>
	.overlay {
		position: fixed;
		inset: 0;
		background: rgba(0, 0, 0, 0.6);
		display: flex;
		align-items: center;
		justify-content: center;
		z-index: 100;
	}
	.viewer {
		background: white;
		padding: 1rem;
		border-radius: 8px;
		max-height: 90vh;
		max-width: 90vw;
		overflow: auto;
	}
	.toolbar {
		display: flex;
		gap: 0.5rem;
		align-items: center;
		margin-bottom: 0.5rem;
	}
	.canvas-wrap {
		overflow: auto;
		max-height: 75vh;
	}
</style>
