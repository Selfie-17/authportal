"""v0 0.4: the semantic search (pgvector) as a LangChain retriever. It finds what the teacher's own notes say about a question of the week.

The manual of a week is mostly a list of tasks, and the evaluator reads it anyway. So only the notes that the teacher attached count here. Without
notes there is nothing to search, and nothing is asked. The portal decides which subject and week are searched.
"""
from .knowledge import embed

NOTES, MOST = "COURSE_MATERIAL", 40


def retriever(client, model, link, work):
    from langchain_core.documents import Document
    from langchain_core.embeddings import Embeddings
    from langchain_core.retrievers import BaseRetriever

    class Vectors(Embeddings):
        """The embedding model on this computer."""

        def embed_documents(self, texts):
            return embed(client, model, texts)

        def embed_query(self, text):
            return self.embed_documents([text])[0]

    class CourseNotes(BaseRetriever):
        vectors: Embeddings = Vectors()

        def find(self, texts):
            """The fitting parts for each text, the best one first. One request for all of them."""
            found = link.ask("search", dict(workId=work, kind=NOTES, vectors=self.vectors.embed_documents(texts)))["results"]
            return [[Document(page_content=hit["text"], metadata={k: hit[k] for k in ("label", "source", "similarity")}) for hit in hits] for hits in found]

        def _get_relevant_documents(self, query, *, run_manager):
            return self.find([query])[0]
    return CourseNotes()


def by_question(retriever, asked):
    """{question number: (label, text)} with the best part of the notes for each question of the manual."""
    asked = [q for q in asked if q["text"].strip()][:MOST]
    found = retriever.find([q["text"] for q in asked]) if asked else []
    return {q["number"]: (docs[0].metadata["label"].removeprefix("Course material: "), docs[0].page_content) for q, docs in zip(asked, found) if docs}
