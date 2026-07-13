from fastapi import FastAPI
from pydantic import BaseModel
from sentence_transformers import SentenceTransformer

app = FastAPI(title="DocuMind Embedder")

model = SentenceTransformer("sentence-transformers/all-MiniLM-L6-v2")


class EmbedRequest(BaseModel):
    texts: list[str]


class EmbedResponse(BaseModel):
    embeddings: list[list[float]]


@app.post("/embed", response_model=EmbedResponse)
def embed(req: EmbedRequest) -> EmbedResponse:
    vectors = model.encode(req.texts, convert_to_numpy=False)
    return EmbedResponse(embeddings=[list(map(float, v)) for v in vectors])


@app.get("/health")
def health():
    return {"status": "UP"}
