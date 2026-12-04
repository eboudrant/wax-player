FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY tools ./tools
COPY tests ./tests
# Phase 0: the image only runs the spike. The real server lands in Phase 1.
ENTRYPOINT ["python", "tools/spike_evo.py"]
CMD ["--list"]
