FROM python:3.12-slim
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 QINGYAN_DIR=/data QINGYAN_BIND=0.0.0.0
WORKDIR /app
COPY requirements.txt ./
RUN python -m pip install --no-cache-dir --only-binary=:all: -r requirements.txt
COPY server.py gateway.py streaming.py mind.py curiosity.py impressions.py notebook.py service.py screen.py session_policy.py thoughtlog.py ./
COPY static/ ./static/
EXPOSE 8787
CMD ["python","server.py"]
